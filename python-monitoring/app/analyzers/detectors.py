"""Anomaly detectors. Each returns zero or one finding for the *recent* window of a series, judged against its own baseline.

Statistical anomalies only: deciding that something is an incident is left to operators (or auto-incident rules).
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from datetime import datetime

import numpy as np
import pandas as pd

from app.analyzers.preprocessing import robust_stats, split_baseline

SENSITIVITY_Z = {"low": 4.0, "medium": 3.0, "high": 2.5}
# Metrics where only an increase is a problem (a latency drop is good news).
UPWARD_ONLY = ("icmp.rtt", "icmp.loss", "cpu.", "mem.", "if.in_errors", "if.out_errors", "if.in_discards", "if.out_discards", "if.util")
UNITS = {"ms": " ms", "pct": " %", "bps": " bps", "errors": " err/s", "discards": " pkt/s"}


@dataclass
class Finding:
    method: str
    observed: float
    baseline: float | None
    low: float | None
    high: float | None
    score: float            # normalised 0..1 (higher = more anomalous)
    direction: str          # HIGH | LOW
    detected_at: datetime
    explanation: str
    extra: dict = field(default_factory=dict)


def fmt(metric: str, v: float | None) -> str:
    if v is None or (isinstance(v, float) and not math.isfinite(v)):
        return "n/a"
    if metric.endswith("_bps"):
        for unit, div in (("Gbps", 1e9), ("Mbps", 1e6), ("kbps", 1e3)):
            if abs(v) >= div:
                return f"{v / div:.1f} {unit}"
        return f"{v:.0f} bps"
    suffix = next((u for k, u in UNITS.items() if metric.endswith(k) or k in metric.split(".")[-1]), "")
    return f"{v:.1f}{suffix}" if abs(v) < 1000 else f"{v:.0f}{suffix}"


def _upward_only(metric: str) -> bool:
    return metric.startswith(UPWARD_ONLY)


def _squash(x: float, scale: float) -> float:
    """Maps [0, ∞) to [0, 1) smoothly: score = 1 - exp(-x / scale)."""
    return float(1 - math.exp(-max(0.0, x) / scale))


# ------------------------------------------------------------------ robust z-score
def zscore(s: pd.Series, metric: str, sensitivity: str = "medium", recent: int = 3) -> Finding | None:
    """Median of the recent window vs the baseline median, in robust standard deviations (MAD)."""
    base, rec = split_baseline(s, recent)
    if len(base) < 20:
        return None
    med, sigma = robust_stats(base)
    observed = float(rec.median())
    z = (observed - med) / sigma
    limit = SENSITIVITY_Z.get(sensitivity, 3.0)
    if abs(z) < limit or (z < 0 and _upward_only(metric)):
        return None
    direction = "HIGH" if z > 0 else "LOW"
    return Finding("ZSCORE", observed, med, med - limit * sigma, med + limit * sigma, _squash(abs(z) - limit, 4), direction,
                   rec.index[-1].to_pydatetime(),
                   f"{metric} {fmt(metric, observed)} is {abs(z):.1f}σ {'above' if z > 0 else 'below'} the baseline "
                   f"({fmt(metric, med)} ± {fmt(metric, sigma)}) over the last {len(rec)} samples.", {"z": round(z, 2)})


# ------------------------------------------------------------------ EWMA band with persistence
def ewma(s: pd.Series, metric: str, sensitivity: str = "medium", span: int = 30, persist: int = 3) -> Finding | None:
    """Last `persist` points all outside mean ± k·std of an exponentially weighted baseline (shifted: no look-ahead)."""
    if len(s) < span + persist + 5:
        return None
    k = SENSITIVITY_Z.get(sensitivity, 3.0)
    mean = s.ewm(span=span, adjust=False).mean().shift(1)
    std = s.ewm(span=span, adjust=False).std().shift(1)
    floor = max(float(s.abs().median()) * 0.02, 1e-6)
    std = std.clip(lower=floor)
    upper, lower = mean + k * std, mean - k * std
    tail = s.iloc[-persist:]
    above = bool((tail > upper.iloc[-persist:]).all())
    below = bool((tail < lower.iloc[-persist:]).all()) and not _upward_only(metric)
    if not (above or below):
        return None
    ref_mean, ref_std = float(mean.iloc[-persist]), float(std.iloc[-persist])
    observed = float(tail.iloc[-1])
    dist = abs(observed - ref_mean) / ref_std
    return Finding("EWMA", observed, ref_mean, ref_mean - k * ref_std, ref_mean + k * ref_std, _squash(dist - k, 4),
                   "HIGH" if above else "LOW", tail.index[-1].to_pydatetime(),
                   f"{metric} stayed {'above' if above else 'below'} its moving-average band "
                   f"({fmt(metric, ref_mean - k * ref_std)}–{fmt(metric, ref_mean + k * ref_std)}) for {persist} consecutive samples "
                   f"(last {fmt(metric, observed)}).")


# ------------------------------------------------------------------ availability change
def availability_change(s: pd.Series, metric: str, recent: int = 3) -> Finding | None:
    """icmp.reachable: a historically available device that stopped answering (or the reverse is not reported)."""
    base, rec = split_baseline(s, recent)
    if len(base) < 20:
        return None
    baseline_avail = float(base.mean())
    recent_avail = float(rec.mean())
    if baseline_avail >= 0.95 and recent_avail <= 0.34:
        return Finding("AVAILABILITY_CHANGE", recent_avail, baseline_avail, 0.95, 1.0, min(1.0, baseline_avail - recent_avail), "LOW",
                       rec.index[-1].to_pydatetime(),
                       f"Device stopped answering ICMP: {recent_avail * 100:.0f}% of the last {len(rec)} checks succeeded "
                       f"after {baseline_avail * 100:.1f}% over the baseline window.")
    return None


# ------------------------------------------------------------------ repeated interface errors
def repeated_errors(s: pd.Series, metric: str, recent: int = 5, min_rate: float = 1.0) -> Finding | None:
    """Errors/discards are normally ~0: a run of non-zero rates is suspicious even without a long baseline."""
    base, rec = split_baseline(s, recent)
    if len(rec) < 3:
        return None
    nonzero = int((rec >= min_rate).sum())
    base_rate = float(base.mean()) if len(base) else 0.0
    if nonzero >= max(3, len(rec) - 1) and float(rec.mean()) > max(min_rate, base_rate * 5):
        observed = float(rec.mean())
        return Finding("THRESHOLD", observed, base_rate, 0.0, max(min_rate, base_rate * 5), _squash(observed, 20), "HIGH",
                       rec.index[-1].to_pydatetime(),
                       f"Repeated {metric.split('.')[-1].replace('_', ' ')}: {nonzero}/{len(rec)} recent samples at ≥ {min_rate:g}/s "
                       f"(mean {observed:.1f}/s vs baseline {base_rate:.2f}/s) — check cabling, duplex or congestion.")
    return None


# ------------------------------------------------------------------ Isolation Forest (multivariate, per device)
def isolation_forest(frame: pd.DataFrame, sensitivity: str = "medium", recent: int = 3, seed: int = 42) -> tuple[Finding, str] | None:
    """
    Fits on the device's own baseline (all metrics aligned in time), scores the recent rows.
    Returns the finding and the metric that deviates most (for the fingerprint), or None.
    """
    from sklearn.ensemble import IsolationForest

    frame = frame.dropna()
    if len(frame) < 60 or frame.shape[1] < 2:
        return None
    base, rec = frame.iloc[:-recent], frame.iloc[-recent:]
    mu, sd = base.mean(), base.std(ddof=0).replace(0, np.nan).fillna(1e-6)
    zb, zr = (base - mu) / sd, (rec - mu) / sd
    # Whitening (PCA on the baseline covariance): Isolation Forest splits along axes, so a broken correlation
    # (e.g. high CPU with unusually low latency) is only isolated once it becomes an extreme value on one axis.
    cov = np.cov(zb.values, rowvar=False)
    eigval, eigvec = np.linalg.eigh(cov)
    w = eigvec / np.sqrt(np.clip(eigval, 1e-6, None))
    xb, xr = zb.values @ w, zr.values @ w
    contamination = {"low": 0.005, "medium": 0.01, "high": 0.02}.get(sensitivity, 0.01)
    model = IsolationForest(n_estimators=200, random_state=seed).fit(xb)
    base_scores = -model.score_samples(xb)                # anomaly score s(x) ∈ (0, 1]; > 0.5 ⇒ anomalous (Liu et al. 2008)
    rec_scores = -model.score_samples(xr)
    # Isolation Forest scores saturate for points beyond the training range, so a quantile of the baseline's own tail is
    # not a usable cut-off. Rule: IF score > 0.5 (anomalous per the original paper) AND squared Mahalanobis distance in the
    # whitened space beyond the χ² critical value — the distance guards against false positives, for every recent point.
    from scipy.stats import chi2

    d2 = (xr ** 2).sum(axis=1)
    critical = float(chi2.ppf(1 - contamination / 10, df=xr.shape[1]))
    if not ((rec_scores > 0.5) & (d2 > critical)).all():
        return None  # the whole recent window must be anomalous (persistence)
    raw = float(rec_scores.mean())
    baseline_raw = float(base_scores.mean())
    score = float(np.clip((raw - baseline_raw) / max(1e-6, 1 - baseline_raw), 0, 1))
    worst = str(zr.abs().mean().idxmax())
    observed = float(rec[worst].iloc[-1])
    contributors = ", ".join(f"{c} {fmt(c, float(rec[c].iloc[-1]))} (usual {fmt(c, float(mu[c]))})"
                             for c in zr.abs().mean().sort_values(ascending=False).index[:2])
    finding = Finding("ISOLATION_FOREST", observed, float(mu[worst]), float(mu[worst] - 3 * sd[worst]), float(mu[worst] + 3 * sd[worst]),
                      score, "HIGH" if observed >= float(mu[worst]) else "LOW", rec.index[-1].to_pydatetime(),
                      f"Isolation Forest flagged an unusual combination over the last {len(rec)} samples: {contributors}.")
    return finding, worst


def severity(score: float, method: str, metric: str) -> str:
    if method == "AVAILABILITY_CHANGE":
        return "CRITICAL"
    if score >= 0.85:
        return "HIGH"
    if score >= 0.4:
        return "WARNING"
    return "INFO"
