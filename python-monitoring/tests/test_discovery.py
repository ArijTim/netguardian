import asyncio
import time
from uuid import uuid4

import pytest

from app.discovery.scanner import RangeRefused, guess_type, hosts_of, validate_range


def test_range_guards():
    assert validate_range("192.168.77.0/24", False).num_addresses == 256
    with pytest.raises(RangeRefused, match="public"):
        validate_range("8.8.8.0/24", False)
    assert validate_range("8.8.8.0/24", True)  # only with an explicit opt-in
    with pytest.raises(RangeRefused, match="too large"):
        validate_range("10.0.0.0/16", False)
    with pytest.raises(RangeRefused):
        validate_range("127.0.0.0/24", False)
    with pytest.raises(RangeRefused):
        validate_range("not-a-range", False)


def test_hosts_exclude_network_and_broadcast():
    hosts = hosts_of(validate_range("192.168.77.0/30", False))
    assert hosts == ["192.168.77.1", "192.168.77.2"]


def test_type_guessing():
    assert guess_type("1.3.6.1.4.1.9.1.2695", "Cisco IOS XE Software, ISR4451") == ("Cisco", "ROUTER", "HIGH")
    assert guess_type("1.3.6.1.4.1.12356.101.1.1", "FortiGate-100F v7.4.3") == ("Fortinet", "FIREWALL", "HIGH")
    assert guess_type("1.3.6.1.4.1.8072.3.2.10", "Linux lab-linux-1 6.1.0") == ("net-snmp", "LINUX_HOST", "HIGH")
    assert guess_type(None, "Linux box") == (None, "LINUX_HOST", "MEDIUM")
    assert guess_type(None, None) == (None, None, None)


def _wait_done(client, job_id, timeout=5.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        st = client.get(f"/api/discovery/jobs/{job_id}").json()
        if st["status"] != "RUNNING":
            return st
        time.sleep(0.05)
    raise AssertionError("job did not finish")


def test_discovery_job_finds_only_answering_hosts(client, network):
    job = str(uuid4())
    r = client.post("/api/discovery/start", json={"jobId": job, "cidr": "192.168.77.0/27", "timeoutMs": 200, "ratePps": 200})
    assert r.status_code == 202 and r.json()["totalHosts"] == 30
    st = _wait_done(client, job)
    assert st["status"] == "COMPLETED" and st["scannedHosts"] == 30
    assert sorted(h["ip"] for h in st["hosts"]) == ["192.168.77.10", "192.168.77.20"]
    assert all(c.startswith("192.168.77.") for c in network.calls)  # never probes outside the range


def test_discovery_refuses_public_and_oversized_ranges(client):
    assert client.post("/api/discovery/start", json={"jobId": str(uuid4()), "cidr": "1.1.1.0/24"}).status_code == 422
    assert client.post("/api/discovery/start", json={"jobId": str(uuid4()), "cidr": "10.0.0.0/20"}).status_code == 422
    assert client.get(f"/api/discovery/jobs/{uuid4()}").status_code == 404


async def test_rate_limit_paces_probes(services, monkeypatch):
    monkeypatch.setenv("DISCOVERY_MAX_RATE_PPS", "20")
    from app.core.config import reset_settings
    from app.schemas.models import DiscoveryStartRequest
    reset_settings()
    t0 = time.monotonic()
    st = services.discovery.start(DiscoveryStartRequest(job_id=uuid4(), cidr="192.168.77.0/28", rate_pps=200))  # capped to 20/s
    while services.discovery.get(st.job_id).status == "RUNNING":
        await asyncio.sleep(0.02)
    assert time.monotonic() - t0 >= 14 / 20 * 0.9  # 14 hosts at ≤ 20 probes/s


async def test_only_one_running_job(services):
    from app.schemas.models import DiscoveryStartRequest
    services.discovery.start(DiscoveryStartRequest(job_id=uuid4(), cidr="192.168.77.0/24", rate_pps=1))
    with pytest.raises(RangeRefused, match="already running"):
        services.discovery.start(DiscoveryStartRequest(job_id=uuid4(), cidr="192.168.78.0/24"))
