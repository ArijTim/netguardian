"""Against the real Docker lab agent (infra/simulation/snmpd). Skipped unless LAB_SNMP_HOST is set."""
import os
from uuid import uuid4

import pytest

from app.collectors.icmp import IcmpCollector
from app.collectors.snmp import SnmpCollector
from app.schemas.models import IcmpCheckRequest, IcmpTarget, SnmpCollectRequest, SnmpCredential

HOST = os.environ.get("LAB_SNMP_HOST")
pytestmark = [pytest.mark.lab, pytest.mark.skipif(not HOST, reason="LAB_SNMP_HOST not set")]


def creds():
    return {
        "v2c": SnmpCredential(version="V2C", community=os.environ["LAB_COMMUNITY"]),
        "v3": SnmpCredential(version="V3", username=os.environ["LAB_V3_USER"], security_level="AUTH_PRIV", auth_protocol="SHA256",
                             auth_key=os.environ["LAB_V3_AUTH"], priv_protocol="AES128", priv_key=os.environ["LAB_V3_PRIV"]),
    }


@pytest.mark.parametrize("version", ["v2c", "v3"])
async def test_real_agent_system_interfaces_host(version):
    res = await SnmpCollector().collect(SnmpCollectRequest(device_id=uuid4(), ip=HOST, credential=creds()[version]))
    assert res.success, res.error
    assert res.system.sys_name == "lab-router-1"
    assert res.system.sys_up_time_ticks and res.system.sys_up_time_ticks > 0
    eth = [i for i in res.interfaces if i.name.startswith("eth")]
    assert eth, [i.name for i in res.interfaces]
    assert eth[0].oper_status == "UP" and eth[0].counters["inOctets"].bits == 64
    assert res.host is not None and res.host.mem_util_pct is not None


async def test_wrong_community_times_out():
    bad = SnmpCredential(version="V2C", community="definitely-wrong")
    res = await SnmpCollector().collect(SnmpCollectRequest(device_id=uuid4(), ip=HOST, timeout_ms=500, retries=0, credential=bad))
    assert not res.success and res.error_code == "TIMEOUT"


async def test_wrong_v3_key_is_an_auth_failure():
    c = creds()["v3"].model_copy(update={"auth_key": "wrong-auth-key"})
    res = await SnmpCollector().collect(SnmpCollectRequest(device_id=uuid4(), ip=HOST, timeout_ms=1000, retries=0, credential=c))
    assert not res.success and res.error_code in {"AUTH_FAILURE", "TIMEOUT"}


async def test_real_icmp():
    res = await IcmpCollector().check(IcmpCheckRequest(targets=[IcmpTarget(device_id=uuid4(), ip=HOST),
                                                                IcmpTarget(device_id=uuid4(), ip=os.environ.get("LAB_DEAD_HOST", "192.0.2.1"))],
                                                       count=2, timeout_ms=500, interval_ms=100))
    assert res[0].reachable and res[0].rtt_avg_ms is not None
    assert not res[1].reachable and res[1].packet_loss_pct == 100
