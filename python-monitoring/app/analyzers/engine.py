"""Runs the detectors over a request's series and assembles de-duplicable anomalies."""
from __future__ import annotations

from collections import defaultdict
from uuid import UUID

import pandas as pd

from app.analyzers import detectors as d
from app.analyzers.preprocessing import InsufficientData, prepare
from app.schemas.models import AnalysisRequest, AnalysisResponse, AnomalyOut, SkippedSeries

ERROR_METRICS = ("if.in_errors", "if.out_errors", "if.in_discards", "if.out_discards")
MULTIVARIATE = ("icmp.rtt_avg_ms", "icmp.loss_pct", "cpu.util_pct", "mem.util_pct")


def fingerprint(device_id: UUID, interface_id: UUID | None, metric: str, direction: str) -> str:
    """Stable identity of an ongoing anomaly: same device/interface/metric/direction ⇒ same fingerprint (no duplicates)."""
    return f"{device_id}|{interface_id or '-'}|{metric}|{direction}"


class AnomalyEngine:
    def __init__(self) -> None:
        self._last: dict[UUID, list[AnomalyOut]] = {}

    def analyze(self, req: AnalysisRequest) -> AnalysisResponse:
        anomalies: list[AnomalyOut] = []
        skipped: list[SkippedSeries] = []
        prepared: dict[tuple[UUID, UUID | None, str], pd.Series] = {}
        sources: dict[tuple[UUID, UUID | None, str], str] = {}

        for s in req.series:
            key = (s.device_id, s.interface_id, s.metric_key)
            try:
                p = prepare([(pt.ts, pt.value) for pt in s.points], req.min_points)
            except InsufficientData as e:
                skipped.append(SkippedSeries(device_id=s.device_id, interface_id=s.interface_id, metric_key=s.metric_key, reason=str(e)))
                continue
            prepared[key] = p.series
            sources[key] = s.source
            findings = self._univariate(p.series, s.metric_key, req)
            # one anomaly per (series, direction): keep the strongest method
            best: dict[str, d.Finding] = {}
            for f in findings:
                if f.direction not in best or f.score > best[f.direction].score:
                    best[f.direction] = f
            for f in best.values():
                anomalies.append(self._out(s.device_id, s.interface_id, s.metric_key, f, s.source))

        if "ISOLATION_FOREST" in req.methods:
            anomalies += self._multivariate(prepared, sources, req, {(a.device_id, a.interface_id, a.metric_key) for a in anomalies})

        by_device: dict[UUID, list[AnomalyOut]] = defaultdict(list)
        for a in anomalies:
            by_device[a.device_id].append(a)
        for s in req.series:
            self._last[s.device_id] = by_device.get(s.device_id, [])
        return AnalysisResponse(anomalies=anomalies, skipped=skipped)

    def last(self, device_id: UUID) -> list[AnomalyOut]:
        return self._last.get(device_id, [])

    # ------------------------------------------------------------------
    def _univariate(self, s: pd.Series, metric: str, req: AnalysisRequest) -> list[d.Finding]:
        out: list[d.Finding] = []
        if metric == "icmp.reachable":
            f = d.availability_change(s, metric)
            return [f] if f else []
        if metric in ERROR_METRICS:
            f = d.repeated_errors(s, metric)
            return [f] if f else []
        if "ZSCORE" in req.methods:
            f = d.zscore(s, metric, req.sensitivity)
            if f:
                out.append(f)
        if "EWMA" in req.methods:
            f = d.ewma(s, metric, req.sensitivity)
            if f:
                out.append(f)
        return out

    def _multivariate(self, prepared, sources, req: AnalysisRequest, already: set) -> list[AnomalyOut]:
        out: list[AnomalyOut] = []
        devices = {k[0] for k in prepared}
        for dev in devices:
            cols = {k[2]: v for k, v in prepared.items() if k[0] == dev and k[1] is None and k[2] in MULTIVARIATE}
            if len(cols) < 2:
                continue
            frame = pd.concat(cols, axis=1).sort_index()
            step = min(v.index.to_series().diff().median() for v in cols.values())
            frame = frame.resample(step).mean().dropna()
            res = d.isolation_forest(frame, req.sensitivity)
            if res is None:
                continue
            finding, metric = res
            if (dev, None, metric) in already:
                continue  # a univariate detector already reported this metric: do not double count
            out.append(self._out(dev, None, metric, finding, sources.get((dev, None, metric), "REAL")))
        return out

    @staticmethod  # expected_low is clamped at 0: every metric in the platform is non-negative
    def _out(device_id: UUID, interface_id: UUID | None, metric: str, f: d.Finding, source: str) -> AnomalyOut:
        return AnomalyOut(device_id=device_id, interface_id=interface_id, metric_key=metric, method=f.method,
                          observed_value=round(f.observed, 4), baseline_value=None if f.baseline is None else round(f.baseline, 4),
                          expected_low=None if f.low is None else round(max(0.0, f.low), 4), expected_high=None if f.high is None else round(f.high, 4),
                          score=round(f.score, 3), severity=d.severity(f.score, f.method, metric), detected_at=f.detected_at,
                          direction=f.direction, fingerprint=fingerprint(device_id, interface_id, metric, f.direction),
                          explanation=f.explanation, source=source)
