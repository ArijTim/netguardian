from uuid import uuid4

from fastapi.testclient import TestClient

from app.core.config import reset_settings
from app.main import create_app
from tests.conftest import TOKEN


def test_health_is_public(client):
    r = client.get("/health", headers={"X-Internal-Token": ""})
    assert r.status_code == 200
    assert r.json()["status"] == "ok"
    assert r.json()["icmpAvailable"] is True


def test_api_requires_internal_token(client):
    body = {"targets": [{"deviceId": str(uuid4()), "ip": "10.0.0.1"}]}
    assert client.post("/api/monitoring/icmp/check", json=body, headers={"X-Internal-Token": "wrong"}).status_code == 401
    del client.headers["X-Internal-Token"]
    assert client.post("/api/monitoring/icmp/check", json=body).status_code == 401


def test_service_fails_closed_without_configured_token(services, monkeypatch):
    monkeypatch.setenv("INTERNAL_API_TOKEN", "")
    reset_settings()
    with TestClient(create_app(services, self_test=False)) as c:
        r = c.post("/api/monitoring/icmp/check", json={"targets": []}, headers={"X-Internal-Token": ""})
        assert r.status_code == 503


def test_icmp_check_reports_reachable_and_unreachable(client, network):
    up, down, broken = str(uuid4()), str(uuid4()), str(uuid4())
    r = client.post("/api/monitoring/icmp/check", json={
        "targets": [{"deviceId": up, "ip": "10.0.0.1"}, {"deviceId": down, "ip": "10.0.0.99"}, {"deviceId": broken, "ip": "10.0.0.66"}],
        "count": 4, "timeoutMs": 500})
    assert r.status_code == 200
    res = {x["deviceId"]: x for x in r.json()["results"]}
    assert res[up]["reachable"] is True and res[up]["packetLossPct"] == 0 and res[up]["rttAvgMs"] == 1.2
    assert res[down]["reachable"] is False and res[down]["packetLossPct"] == 100 and res[down]["rttAvgMs"] is None
    assert "500 ms" in res[down]["error"]
    # a socket error on one host never fails the batch
    assert res[broken]["reachable"] is False and res[broken]["error"].startswith("PermissionError")
    assert all(x["source"] == "REAL" for x in res.values())

    hist = client.get(f"/api/monitoring/icmp/history/{up}").json()
    assert len(hist) == 1 and hist[0]["reachable"] is True


def test_icmp_request_validation_does_not_echo_body(client):
    r = client.post("/api/monitoring/icmp/check", json={"targets": [{"deviceId": str(uuid4()), "ip": "not-an-ip"}], "count": 99})
    assert r.status_code == 422
    fields = {e["field"] for e in r.json()["errors"]}
    assert "targets.0.ip" in fields and "count" in fields
    assert "not-an-ip" not in r.text


def test_token_constant_is_used():
    assert TOKEN
