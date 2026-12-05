"""Turns irregular metric samples into clean, evenly spaced series for the detectors."""
from __future__ import annotations

from dataclasses import dataclass

import numpy as np
import pandas as pd

MIN_POINTS = 30          # below this a baseline is not statistically meaningful
MAX_GAP_FILL = 3         # interpolate at most 3 consecutive missing buckets


@dataclass(frozen=True)
class Prepared:
    series: pd.Series     # float values indexed by UTC timestamps, regular step
    step: pd.Timedelta
    raw_points: int


class InsufficientData(ValueError):
    pass


def prepare(points: list[tuple[str, float | None]], min_points: int = MIN_POINTS) -> Prepared:
    """
    - drops nulls / non-finite values and duplicated timestamps (keeps the last),
    - infers the sampling step as the median spacing and resamples onto it (mean per bucket),
    - linearly fills short gaps only (a long outage stays a gap, it is not invented),
    - requires `min_points` real samples.
    """
    if not points:
        raise InsufficientData("no data")
    df = pd.DataFrame(points, columns=["ts", "value"])
    df["ts"] = pd.to_datetime(df["ts"], utc=True, errors="coerce")
    df["value"] = pd.to_numeric(df["value"], errors="coerce")
    df = df.dropna()
    df = df[np.isfinite(df["value"])]
    df = df.drop_duplicates("ts", keep="last").sort_values("ts")
    if len(df) < min_points:
        raise InsufficientData(f"insufficient data ({len(df)} < {min_points} points)")
    s = df.set_index("ts")["value"].astype(float)
    step = s.index.to_series().diff().dropna().median()
    if pd.isna(step) or step <= pd.Timedelta(0):
        raise InsufficientData("cannot infer sampling step")
    step = max(step, pd.Timedelta(seconds=10)).round("s")
    regular = s.resample(step).mean().interpolate(limit=MAX_GAP_FILL, limit_area="inside")
    return Prepared(series=regular.dropna(), step=step, raw_points=len(df))


def split_baseline(s: pd.Series, recent: int) -> tuple[pd.Series, pd.Series]:
    """Baseline = everything before the last `recent` points; the detectors judge only the recent window."""
    recent = max(1, min(recent, len(s) // 4))
    return s.iloc[:-recent], s.iloc[-recent:]


def robust_stats(x: pd.Series) -> tuple[float, float]:
    """Median and a robust standard deviation (1.4826 × MAD), with a floor so flat series do not divide by ~0."""
    med = float(x.median())
    mad = float((x - med).abs().median()) * 1.4826
    sigma = mad if mad > 0 else float(x.std(ddof=0))  # MAD is 0 on mostly-constant series: fall back to std
    floor = max(abs(med) * 0.02, 1e-6)
    return med, max(sigma, floor)
