from datetime import datetime, timedelta, timezone
from uuid import uuid4

import numpy as np

from app.analyzers.engine import AnomalyEngine, fingerprint
from app.analyzers.preprocessing import InsufficientData, prepare
from app.schemas.models import AnalysisRequest

T0 = datetime(2026, 12, 1, tzinfo=timezone.utc)
RNG = np.random.default_rng(7)


def pts(values, step_s=300):
    return [{"ts": (T0 + timedelta(seconds=i * step_s)).isoformat(), "value": None if v is None else float(v)} for i, v in enumerate(values)]


def series(metric, values, dev=None, iface=None, source="REAL"):
    return {"deviceId": str(dev or uuid4()), "interfaceId": str(iface) if iface else None, "metricKey": metric, "source": source, "points": pts(values)}


def run(*s, **kw):
    return AnomalyEngine().analyze(AnalysisRequest.model_validate({"series": list(s), **kw}))


def normal(n=288, mean=3.0, sd=0.3):
    return RNG.normal(mean, sd, n).clip(min=0.05)


# ------------------------------------------------------------------ preprocessing
def test_prepare_resamples_and_refuses_short_series():
    vals = list(normal(40))
    vals[10] = None
    p = prepare([(x["ts"], x["value"]) for x in pts(vals)])
    assert p.step == np.timedelta64(300, "s") and p.raw_points == 39 and len(p.series) == 40  # short gap interpolated
    try:
        prepare([(x["ts"], x["value"]) for x in pts([1, 2, 3])])
        raise AssertionError("expected InsufficientData")
    except InsufficientData as e:
        assert "insufficient data" in str(e)


# ------------------------------------------------------------------ detectors
def test_normal_noise_produces_no_anomaly():
    dev = uuid4()
    res = run(series("icmp.rtt_avg_ms", normal(), dev), series("cpu.util_pct", normal(mean=30, sd=4), dev),
              series("mem.util_pct", normal(mean=55, sd=2), dev), series("icmp.loss_pct", np.zeros(288), dev))
    assert res.anomalies == []


def test_latency_spike_is_detected_with_explanation_and_fingerprint():
    dev = uuid4()
    vals = normal()
    vals[-3:] = [48.0, 51.0, 49.5]
    res = run(series("icmp.rtt_avg_ms", vals, dev), methods=["ZSCORE", "EWMA"])
    assert len(res.anomalies) == 1  # one finding per series and direction, strongest method kept
    a = res.anomalies[0]
    assert a.direction == "HIGH" and a.method in {"ZSCORE", "EWMA"}
    assert a.fingerprint == fingerprint(dev, None, "icmp.rtt_avg_ms", "HIGH")
    assert a.expected_high < 10 < a.observed_value
    assert a.severity in {"HIGH", "WARNING"} and 0 < a.score <= 1
    assert "icmp.rtt_avg_ms" in a.explanation and "ms" in a.explanation


def test_expected_range_never_goes_below_zero():
    # low-level, noisy CPU (as on an idle lab host): mean - k*sigma is negative, but a percentage cannot be
    vals = RNG.normal(7.5, 3.8, 288).clip(min=0)
    vals[-3:] = [90.0, 91.0, 89.0]
    a = run(series("cpu.util_pct", vals), methods=["ZSCORE"]).anomalies[0]
    assert a.expected_low == 0.0 and a.expected_high > 7.5


def test_latency_drop_is_not_an_anomaly():
    vals = normal(mean=20, sd=1)
    vals[-3:] = [2.0, 2.1, 1.9]
    assert run(series("icmp.rtt_avg_ms", vals)).anomalies == []


def test_traffic_drop_is_reported_low():
    vals = normal(mean=200e6, sd=10e6)
    vals[-3:] = [5e6, 4e6, 6e6]
    res = run(series("if.in_bps", vals, iface=uuid4()), methods=["ZSCORE"])
    assert res.anomalies[0].direction == "LOW" and "below" in res.anomalies[0].explanation
    assert "Mbps" in res.anomalies[0].explanation


def test_availability_change_is_critical():
    vals = np.ones(100)
    vals[-3:] = 0
    a = run(series("icmp.reachable", vals)).anomalies[0]
    assert a.method == "AVAILABILITY_CHANGE" and a.severity == "CRITICAL"
    assert "stopped answering ICMP" in a.explanation


def test_repeated_interface_errors():
    vals = np.zeros(100)
    vals[-5:] = [20, 30, 25, 40, 35]
    a = run(series("if.in_errors", vals, iface=uuid4())).anomalies[0]
    assert a.method == "THRESHOLD" and "Repeated in errors" in a.explanation
    # a single error burst is not "repeated"
    once = np.zeros(100)
    once[-1] = 50
    assert run(series("if.in_errors", once, iface=uuid4())).anomalies == []


def test_isolation_forest_catches_an_unusual_combination():
    dev = uuid4()
    n = 288
    load = RNG.normal(0, 1, n)
    cpu = 40 + 8 * load + RNG.normal(0, 1, n)          # CPU and latency normally move together
    rtt = 5 + 1.0 * load + RNG.normal(0, 0.12, n)
    cpu[-3:] = [55, 56, 55]                              # each value alone stays within ~2σ of its own baseline…
    rtt[-3:] = [3.2, 3.1, 3.2]                           # …but high CPU with low latency never happens
    res = run(series("cpu.util_pct", cpu, dev), series("icmp.rtt_avg_ms", rtt, dev))
    methods = {a.method for a in res.anomalies}
    assert "ISOLATION_FOREST" in methods, [(a.method, a.metric_key) for a in res.anomalies]
    iso = next(a for a in res.anomalies if a.method == "ISOLATION_FOREST")
    assert "unusual combination" in iso.explanation and iso.device_id == dev


def test_short_series_are_skipped_with_reason_and_source_is_kept():
    res = run(series("cpu.util_pct", [10, 11, 12]), series("icmp.rtt_avg_ms", np.r_[normal(100), [60, 61, 62]], source="SIMULATED"))
    assert res.skipped and "insufficient data" in res.skipped[0].reason
    assert res.anomalies and res.anomalies[0].source == "SIMULATED"


def test_same_ongoing_anomaly_keeps_its_fingerprint():
    dev = uuid4()
    vals = normal()
    vals[-3:] = 50
    first = run(series("icmp.rtt_avg_ms", vals, dev)).anomalies[0].fingerprint
    vals2 = np.r_[vals[1:], [52.0]]
    second = run(series("icmp.rtt_avg_ms", vals2, dev)).anomalies[0].fingerprint
    assert first == second


# ------------------------------------------------------------------ API
def test_analyze_api(client):
    dev = uuid4()
    vals = normal()
    vals[-3:] = 60
    body = {"series": [series("icmp.rtt_avg_ms", vals, dev)], "sensitivity": "medium"}
    r = client.post("/api/ai/anomalies/analyze", json=body)
    assert r.status_code == 200
    data = r.json()
    assert data["anomalies"][0]["fingerprint"].startswith(str(dev))
    assert client.get(f"/api/ai/anomalies/{dev}").json()[0]["metricKey"] == "icmp.rtt_avg_ms"
    assert client.post("/api/ai/anomalies/analyze", json={"series": []}).status_code == 422


def test_false_positive_rate_on_normal_behaviour():
    """25 independent devices with healthy, noisy (diurnal) metrics: no anomaly may be reported."""
    reported = []
    for seed in range(25):
        rng = np.random.default_rng(1000 + seed)
        t = np.arange(288)
        daily = np.sin(2 * np.pi * t / 288)
        dev = uuid4()
        res = run(series("icmp.rtt_avg_ms", 3 + 0.5 * daily + rng.normal(0, 0.3, 288), dev),
                  series("cpu.util_pct", 35 + 10 * daily + rng.normal(0, 3, 288), dev),
                  series("mem.util_pct", 60 + rng.normal(0, 1.5, 288), dev),
                  series("icmp.loss_pct", np.zeros(288), dev))
        reported += [(seed, a.method, a.metric_key) for a in res.anomalies]
    assert reported == [], reported
