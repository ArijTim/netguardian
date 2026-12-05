from __future__ import annotations

from dataclasses import dataclass

import pytest
from fastapi.testclient import TestClient

from app.collectors.icmp import IcmpCollector
from app.collectors.snmp import SnmpCollector
from app.core.config import reset_settings
from app.discovery.scanner import DiscoveryManager
from app.main import Services, create_app

TOKEN = "test-internal-token"


@dataclass
class FakeHost:
    address: str
    packets_sent: int
    packets_received: int
    min_rtt: float = 0.0
    avg_rtt: float = 0.0
    max_rtt: float = 0.0


class FakeNetwork:
    """Deterministic ICMP: `alive` maps IP → RTT in ms; anything else times out."""

    def __init__(self, alive: dict[str, float] | None = None, fail: set[str] | None = None) -> None:
        self.alive = alive or {}
        self.fail = fail or set()
        self.calls: list[str] = []

    async def ping(self, address, count, interval, timeout, privileged):
        self.calls.append(address)
        if address in self.fail:
            raise PermissionError("socket not permitted")
        if address in self.alive:
            rtt = self.alive[address]
            return FakeHost(address, count, count, rtt * 0.8, rtt, rtt * 1.5)
        return FakeHost(address, count, 0)


@pytest.fixture(autouse=True)
def env(monkeypatch):
    monkeypatch.setenv("INTERNAL_API_TOKEN", TOKEN)
    monkeypatch.setenv("DISCOVERY_MAX_RATE_PPS", "200")
    reset_settings()
    yield
    reset_settings()


@pytest.fixture
def network() -> FakeNetwork:
    return FakeNetwork({"10.0.0.1": 1.2, "192.168.77.10": 0.3, "192.168.77.20": 0.4}, fail={"10.0.0.66"})


@pytest.fixture
def services(network) -> Services:
    icmp = IcmpCollector(ping=network.ping)
    snmp = SnmpCollector(session_factory=None)
    return Services(icmp=icmp, snmp=snmp, discovery=DiscoveryManager(icmp, snmp), icmp_available=True)


@pytest.fixture
def client(services):
    with TestClient(create_app(services, self_test=False)) as c:
        c.headers["X-Internal-Token"] = TOKEN
        yield c
