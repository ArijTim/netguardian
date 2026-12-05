from uuid import uuid4

import pytest

from app.collectors.snmp import (HR_PROCESSOR_LOAD, HR_STORAGE, IF_COLUMNS, IFX_COLUMNS, SYS, SnmpCollector, SnmpError,
                                 assemble_interfaces, cpu_from_loads, format_mac, ram_util)
from app.schemas.models import SnmpCollectRequest, SnmpCredential


class FakeSession:
    def __init__(self, get_values=None, tables=None, error: SnmpError | None = None):
        self.get_values = get_values or {}
        self.tables = tables or {}
        self.error = error

    async def get(self, oids):
        if self.error:
            raise self.error
        return {o: self.get_values.get(o) for o in oids}

    async def walk(self, oid):
        if self.error:
            raise self.error
        return dict(self.tables.get(oid, {}))


def factory(session):
    async def make(ip, cred, timing):
        return session
    return make


V2 = {"version": "V2C", "community": "lab-community"}


def req(**kw):
    return SnmpCollectRequest(device_id=uuid4(), ip="192.168.77.10", credential=SnmpCredential(**V2), **kw)


# ------------------------------------------------------------------ pure helpers
def test_prefers_64bit_counters_and_high_speed():
    cols = {
        "descr": {1: b"lo", 2: b"eth0"}, "speed": {1: 10_000_000, 2: 4_294_967_295}, "admin": {1: 1, 2: 1}, "oper": {1: 1, 2: 2},
        "in_octets": {1: 100, 2: 4_000_000_000}, "out_octets": {1: 100, 2: 5}, "in_errors": {2: 7},
        "hc_in_octets": {2: 18_000_000_000_000}, "high_speed": {2: 10_000}, "name": {2: b"eth0"},
        "phys": {2: bytes([0x02, 0x42, 0xAC, 0x11, 0x00, 0x02])}, "alias": {2: b"uplink"},
    }
    ifs = {i.if_index: i for i in assemble_interfaces(cols)}
    eth = ifs[2]
    assert eth.counters["inOctets"].bits == 64 and eth.counters["inOctets"].value == "18000000000000"
    assert eth.counters["outOctets"].bits == 32  # no HC column for out → legacy counter
    assert eth.counters["inErrors"].value == "7"
    assert eth.speed_bps == 10_000_000_000  # ifHighSpeed beats saturated ifSpeed
    assert eth.oper_status == "DOWN" and eth.admin_status == "UP"
    assert eth.mac == "02:42:ac:11:00:02" and eth.alias == "uplink"
    assert ifs[1].name == "lo" and ifs[1].speed_bps == 10_000_000


def test_helpers():
    assert format_mac(b"\x00\x11\x22\x33\x44\x55") == "00:11:22:33:44:55"
    assert format_mac(b"") is None
    assert cpu_from_loads({1: 10, 2: 30}) == 20.0
    assert cpu_from_loads({}) is None
    storage = {"type": {1: "1.3.6.1.2.1.25.2.1.4", 2: "1.3.6.1.2.1.25.2.1.2"}, "size": {1: 100, 2: 2000}, "used": {1: 99, 2: 500}}
    assert ram_util(storage) == 25.0
    assert ram_util({"type": {}}) is None


# ------------------------------------------------------------------ collector
async def test_collect_with_unsupported_oids_is_not_fatal():
    session = FakeSession(
        get_values={SYS["sys_descr"]: b"Linux lab-router-1", SYS["sys_up_time_ticks"]: 12345, SYS["sys_name"]: b"lab-router-1"},
        tables={IF_COLUMNS["descr"]: {1: b"eth0"}, IF_COLUMNS["oper"]: {1: 1}, IF_COLUMNS["admin"]: {1: 1}, IF_COLUMNS["in_octets"]: {1: 42}})
    res = await SnmpCollector(session_factory=factory(session)).collect(req())
    assert res.success
    assert res.system.sys_name == "lab-router-1" and res.system.sys_up_time_ticks == 12345
    assert SYS["sys_location"] in res.unsupported
    assert IFX_COLUMNS["hc_in_octets"] in res.unsupported
    assert HR_PROCESSOR_LOAD in res.unsupported and HR_STORAGE["type"] in res.unsupported
    assert res.interfaces[0].counters["inOctets"].value == "42"
    assert res.host.cpu_util_pct is None


@pytest.mark.parametrize("code", ["TIMEOUT", "AUTH_FAILURE"])
async def test_errors_are_classified(code):
    res = await SnmpCollector(session_factory=factory(FakeSession(error=SnmpError(code, "x")))).collect(req())
    assert not res.success and res.error_code == code


async def test_unexpected_exception_does_not_leak_details():
    async def boom(ip, cred, timing):
        raise RuntimeError(f"secret was {cred.community}")
    res = await SnmpCollector(session_factory=boom).collect(req())
    assert not res.success and res.error == "RuntimeError" and "lab-community" not in res.model_dump_json()


async def test_agent_without_system_group_fails_cleanly():
    res = await SnmpCollector(session_factory=factory(FakeSession())).collect(req(profile=["system"]))
    assert not res.success and res.error_code == "NO_SUCH_OBJECT"


def test_credential_validation_and_repr():
    with pytest.raises(ValueError):
        SnmpCredential(version="V2C")
    with pytest.raises(ValueError):
        SnmpCredential(version="V3", username="u", security_level="AUTH_PRIV", auth_protocol="SHA256", auth_key="short")
    c = SnmpCredential(version="V3", username="ng", security_level="AUTH_PRIV", auth_protocol="SHA256", auth_key="authkey123",
                       priv_protocol="AES128", priv_key="privkey123")
    assert "authkey123" not in repr(c) and "privkey123" not in str(c)


def test_snmp_api_roundtrip(client, services):
    services.snmp._factory = factory(FakeSession(get_values={SYS["sys_name"]: b"lab"}))
    dev = str(uuid4())
    r = client.post("/api/monitoring/snmp/collect", json={"deviceId": dev, "ip": "192.168.77.10", "profile": ["system"],
                                                          "credential": {"version": "V2C", "community": "lab-community"}})
    assert r.status_code == 200 and r.json()["system"]["sysName"] == "lab"
    assert "lab-community" not in r.text
    assert client.get(f"/api/monitoring/snmp/interfaces/{dev}").status_code == 200
    assert client.get(f"/api/monitoring/snmp/interfaces/{uuid4()}").status_code == 404
