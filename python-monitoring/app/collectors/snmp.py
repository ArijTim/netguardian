"""SNMP v2c / v3 collection with pysnmp 7 (asyncio, v3arch).

Returns RAW counters plus sysUpTime: monitoring-service owns the previous sample and computes rates
(wraps, Counter64, discontinuities). Unsupported OIDs are reported, never fatal.
"""
from __future__ import annotations

import logging
import time
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Protocol

from app.schemas.models import Counter, SnmpCollectRequest, SnmpCollectResponse, SnmpCredential, SnmpHost, SnmpInterface, SnmpSystem

log = logging.getLogger(__name__)

# ------------------------------------------------------------------ OIDs (MIB-II, IF-MIB, HOST-RESOURCES-MIB)
SYS = {
    "sys_descr": "1.3.6.1.2.1.1.1.0",
    "sys_object_id": "1.3.6.1.2.1.1.2.0",
    "sys_up_time_ticks": "1.3.6.1.2.1.1.3.0",
    "sys_name": "1.3.6.1.2.1.1.5.0",
    "sys_location": "1.3.6.1.2.1.1.6.0",
}
IF_COLUMNS = {
    "descr": "1.3.6.1.2.1.2.2.1.2", "type": "1.3.6.1.2.1.2.2.1.3", "mtu": "1.3.6.1.2.1.2.2.1.4", "speed": "1.3.6.1.2.1.2.2.1.5",
    "phys": "1.3.6.1.2.1.2.2.1.6", "admin": "1.3.6.1.2.1.2.2.1.7", "oper": "1.3.6.1.2.1.2.2.1.8",
    "in_octets": "1.3.6.1.2.1.2.2.1.10", "in_discards": "1.3.6.1.2.1.2.2.1.13", "in_errors": "1.3.6.1.2.1.2.2.1.14",
    "out_octets": "1.3.6.1.2.1.2.2.1.16", "out_discards": "1.3.6.1.2.1.2.2.1.19", "out_errors": "1.3.6.1.2.1.2.2.1.20",
}
IFX_COLUMNS = {
    "name": "1.3.6.1.2.1.31.1.1.1.1", "hc_in_octets": "1.3.6.1.2.1.31.1.1.1.6", "hc_out_octets": "1.3.6.1.2.1.31.1.1.1.10",
    "high_speed": "1.3.6.1.2.1.31.1.1.1.15", "alias": "1.3.6.1.2.1.31.1.1.1.18", "discontinuity": "1.3.6.1.2.1.31.1.1.1.19",
}
HR_PROCESSOR_LOAD = "1.3.6.1.2.1.25.3.3.1.2"
HR_STORAGE = {"type": "1.3.6.1.2.1.25.2.3.1.2", "units": "1.3.6.1.2.1.25.2.3.1.4", "size": "1.3.6.1.2.1.25.2.3.1.5", "used": "1.3.6.1.2.1.25.2.3.1.6"}
HR_STORAGE_RAM = "1.3.6.1.2.1.25.2.1.2"

IF_STATUS = {1: "UP", 2: "DOWN", 3: "TESTING", 4: "UNKNOWN", 5: "DORMANT", 6: "NOT_PRESENT", 7: "LOWER_LAYER_DOWN"}
ADMIN_STATUS = {1: "UP", 2: "DOWN", 3: "TESTING"}


class SnmpError(Exception):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


class Session(Protocol):
    """Minimal SNMP access used by the collector (real: pysnmp; tests: in-memory fake)."""

    async def get(self, oids: list[str]) -> dict[str, Any | None]: ...

    async def walk(self, oid: str) -> dict[int, Any]: ...


# ------------------------------------------------------------------ pure helpers (unit-tested)
def format_mac(raw: Any) -> str | None:
    b = raw if isinstance(raw, (bytes, bytearray)) else None
    if b is None and hasattr(raw, "asOctets"):
        b = raw.asOctets()
    if not b or len(b) != 6:
        return None
    return ":".join(f"{x:02x}" for x in b)


def to_text(v: Any) -> str | None:
    if v is None:
        return None
    if isinstance(v, (bytes, bytearray)):
        return v.decode("utf-8", errors="replace").strip("\x00").strip() or None
    if hasattr(v, "asOctets") and not hasattr(v, "asTuple"):
        return to_text(v.asOctets())
    if hasattr(v, "prettyPrint"):
        return v.prettyPrint()
    return str(v)


def to_int(v: Any) -> int | None:
    try:
        return None if v is None else int(v)
    except (TypeError, ValueError):
        return None


def assemble_interfaces(cols: dict[str, dict[int, Any]]) -> list[SnmpInterface]:
    """Joins ifTable + ifXTable columns by ifIndex. 64-bit ifHC* counters are preferred over 32-bit ones."""
    indexes = sorted(set().union(*[set(c.keys()) for c in cols.values()]) if cols else set())
    out: list[SnmpInterface] = []
    for idx in indexes:
        g = lambda k: cols.get(k, {}).get(idx)  # noqa: E731
        counters: dict[str, Counter] = {}
        for key, hc, legacy in (("inOctets", "hc_in_octets", "in_octets"), ("outOctets", "hc_out_octets", "out_octets")):
            if to_int(g(hc)) is not None:
                counters[key] = Counter(value=str(to_int(g(hc))), bits=64)
            elif to_int(g(legacy)) is not None:
                counters[key] = Counter(value=str(to_int(g(legacy))), bits=32)
        for key, col in (("inErrors", "in_errors"), ("outErrors", "out_errors"), ("inDiscards", "in_discards"), ("outDiscards", "out_discards")):
            if to_int(g(col)) is not None:
                counters[key] = Counter(value=str(to_int(g(col))), bits=32)
        high = to_int(g("high_speed"))
        speed = to_int(g("speed"))
        # ifSpeed saturates at 4,294,967,295 → use ifHighSpeed (Mbps) when present and non-zero
        speed_bps = high * 1_000_000 if high else speed
        name = to_text(g("name")) or to_text(g("descr")) or f"if{idx}"
        out.append(SnmpInterface(
            if_index=idx, name=name[:128], descr=(to_text(g("descr")) or None), alias=to_text(g("alias")),
            type=to_int(g("type")), mtu=to_int(g("mtu")), speed_bps=speed_bps, mac=format_mac(g("phys")),
            admin_status=ADMIN_STATUS.get(to_int(g("admin")) or 0, "UNKNOWN"),
            oper_status=IF_STATUS.get(to_int(g("oper")) or 0, "UNKNOWN"),
            counters=counters, counter_discontinuity_time=to_int(g("discontinuity")),
        ))
    return out


def cpu_from_loads(loads: dict[int, Any]) -> float | None:
    values = [to_int(v) for v in loads.values() if to_int(v) is not None]
    return round(sum(values) / len(values), 2) if values else None


def ram_util(storage: dict[str, dict[int, Any]]) -> float | None:
    for idx, t in storage.get("type", {}).items():
        if to_text(t) in (HR_STORAGE_RAM, "HOST-RESOURCES-TYPES::hrStorageRam") or str(t).endswith("25.2.1.2"):
            size = to_int(storage.get("size", {}).get(idx))
            used = to_int(storage.get("used", {}).get(idx))
            if size and used is not None and size > 0:
                return round(100.0 * used / size, 2)
    return None


# ------------------------------------------------------------------ collector
@dataclass
class _Timing:
    timeout_s: float
    retries: int


class SnmpCollector:
    def __init__(self, session_factory=None) -> None:
        self._factory = session_factory or PysnmpSession.create
        self._last: dict[str, SnmpCollectResponse] = {}

    async def collect(self, req: SnmpCollectRequest) -> SnmpCollectResponse:
        started = datetime.now(timezone.utc)
        t0 = time.monotonic()
        unsupported: list[str] = []
        try:
            session = await self._factory(req.ip, req.credential, _Timing(req.timeout_ms / 1000, req.retries))
            system = None
            if "system" in req.profile or "interfaces" in req.profile:
                values = await session.get(list(SYS.values()))
                unsupported += [oid for oid, v in values.items() if v is None]
                if all(v is None for v in values.values()):
                    raise SnmpError("NO_SUCH_OBJECT", "Agent answered but exposes no MIB-II system group")
                system = SnmpSystem(
                    sys_descr=to_text(values.get(SYS["sys_descr"])), sys_object_id=to_text(values.get(SYS["sys_object_id"])),
                    sys_up_time_ticks=to_int(values.get(SYS["sys_up_time_ticks"])), sys_name=to_text(values.get(SYS["sys_name"])),
                    sys_location=to_text(values.get(SYS["sys_location"])))
            interfaces: list[SnmpInterface] = []
            if "interfaces" in req.profile:
                cols: dict[str, dict[int, Any]] = {}
                for key, oid in {**IF_COLUMNS, **IFX_COLUMNS}.items():
                    col = await session.walk(oid)
                    if col:
                        cols[key] = col
                    elif key in IFX_COLUMNS:
                        unsupported.append(oid)  # ifXTable is optional on old agents
                interfaces = assemble_interfaces(cols)
            host = None
            if "host" in req.profile:
                loads = await session.walk(HR_PROCESSOR_LOAD)
                storage = {k: await session.walk(oid) for k, oid in HR_STORAGE.items()}
                if not loads:
                    unsupported.append(HR_PROCESSOR_LOAD)
                if not storage.get("type"):
                    unsupported.append(HR_STORAGE["type"])
                host = SnmpHost(cpu_util_pct=cpu_from_loads(loads), mem_util_pct=ram_util(storage))
            res = SnmpCollectResponse(device_id=req.device_id, collected_at=started, duration_ms=int((time.monotonic() - t0) * 1000),
                                      success=True, system=system, interfaces=interfaces, host=host, unsupported=unsupported)
        except SnmpError as e:
            res = SnmpCollectResponse(device_id=req.device_id, collected_at=started, duration_ms=int((time.monotonic() - t0) * 1000),
                                      success=False, error=str(e)[:300], error_code=e.code, unsupported=unsupported)
        except Exception as e:  # never leak a stack trace (or a credential) to the caller
            log.warning("SNMP collection error", extra={"device_id": str(req.device_id)})
            res = SnmpCollectResponse(device_id=req.device_id, collected_at=started, duration_ms=int((time.monotonic() - t0) * 1000),
                                      success=False, error=f"{type(e).__name__}", error_code="INTERNAL", unsupported=unsupported)
        self._last[str(req.device_id)] = res
        return res

    def last(self, device_id: str) -> SnmpCollectResponse | None:
        return self._last.get(device_id)


# ------------------------------------------------------------------ pysnmp implementation
def _auth_data(cred: SnmpCredential):
    from pysnmp.hlapi.v3arch.asyncio import (CommunityData, UsmUserData, usmAesCfb128Protocol,
                                             usmAesCfb192Protocol, usmAesCfb256Protocol, usmDESPrivProtocol,
                                             usmHMAC128SHA224AuthProtocol, usmHMAC192SHA256AuthProtocol,
                                             usmHMAC256SHA384AuthProtocol, usmHMAC384SHA512AuthProtocol,
                                             usmHMACMD5AuthProtocol, usmHMACSHAAuthProtocol, usmNoAuthProtocol, usmNoPrivProtocol)
    if cred.version == "V2C":
        return CommunityData(cred.community, mpModel=1)
    auth = {"MD5": usmHMACMD5AuthProtocol, "SHA": usmHMACSHAAuthProtocol, "SHA224": usmHMAC128SHA224AuthProtocol,
            "SHA256": usmHMAC192SHA256AuthProtocol, "SHA384": usmHMAC256SHA384AuthProtocol, "SHA512": usmHMAC384SHA512AuthProtocol}
    priv = {"DES": usmDESPrivProtocol, "AES128": usmAesCfb128Protocol, "AES192": usmAesCfb192Protocol, "AES256": usmAesCfb256Protocol}
    level = cred.security_level or "AUTH_PRIV"
    if level == "NO_AUTH_NO_PRIV":
        return UsmUserData(cred.username, authProtocol=usmNoAuthProtocol, privProtocol=usmNoPrivProtocol)
    if level == "AUTH_NO_PRIV":
        return UsmUserData(cred.username, authKey=cred.auth_key, authProtocol=auth[cred.auth_protocol], privProtocol=usmNoPrivProtocol)
    return UsmUserData(cred.username, authKey=cred.auth_key, privKey=cred.priv_key,
                       authProtocol=auth[cred.auth_protocol], privProtocol=priv[cred.priv_protocol])


def _classify(indication: Any) -> SnmpError:
    text = str(indication)
    low = text.lower()
    if "timeout" in low or "no snmp response" in low:
        return SnmpError("TIMEOUT", "No SNMP response before timeout")
    if any(k in low for k in ("unknownusername", "usm user", "digest", "authoriz", "decrypt", "unknown user", "notintimewindow")):
        return SnmpError("AUTH_FAILURE", "SNMP authentication failed")
    return SnmpError("SNMP_ERROR", text[:200])


class PysnmpSession:
    MAX_ROWS = 4096  # walk safety bound

    def __init__(self, engine, auth, transport) -> None:
        self._engine, self._auth, self._transport = engine, auth, transport

    @classmethod
    async def create(cls, ip: str, cred: SnmpCredential, timing: _Timing) -> "PysnmpSession":
        from pysnmp.hlapi.v3arch.asyncio import SnmpEngine, UdpTransportTarget

        transport = await UdpTransportTarget.create((ip, cred.port), timeout=timing.timeout_s, retries=timing.retries)
        return cls(SnmpEngine(), _auth_data(cred), transport)

    async def get(self, oids: list[str]) -> dict[str, Any | None]:
        from pysnmp.hlapi.v3arch.asyncio import ContextData, ObjectIdentity, ObjectType, get_cmd
        from pysnmp.proto.rfc1905 import EndOfMibView, NoSuchInstance, NoSuchObject

        ind, status, _idx, binds = await get_cmd(self._engine, self._auth, self._transport, ContextData(),
                                                 *[ObjectType(ObjectIdentity(o)) for o in oids])
        if ind:
            raise _classify(ind)
        if status:
            # noSuchName (v1-style) on one OID: query individually so the others still return
            out: dict[str, Any | None] = {}
            for o in oids:
                i2, s2, _, b2 = await get_cmd(self._engine, self._auth, self._transport, ContextData(), ObjectType(ObjectIdentity(o)))
                if i2:
                    raise _classify(i2)
                out[o] = None if s2 or isinstance(b2[0][1], (NoSuchObject, NoSuchInstance, EndOfMibView)) else b2[0][1]
            return out
        return {str(name): (None if isinstance(val, (NoSuchObject, NoSuchInstance, EndOfMibView)) else val) for name, val in binds}

    async def walk(self, oid: str) -> dict[int, Any]:
        from pysnmp.hlapi.v3arch.asyncio import ContextData, ObjectIdentity, ObjectType, bulk_walk_cmd
        from pysnmp.proto.rfc1905 import EndOfMibView, NoSuchInstance, NoSuchObject

        out: dict[int, Any] = {}
        prefix = oid + "."
        async for ind, status, _idx, binds in bulk_walk_cmd(self._engine, self._auth, self._transport, ContextData(), 0, 25,
                                                            ObjectType(ObjectIdentity(oid)), lexicographicMode=False):
            if ind:
                raise _classify(ind)
            if status:
                break
            for name, val in binds:
                n = str(name)
                if not n.startswith(prefix) or isinstance(val, (NoSuchObject, NoSuchInstance, EndOfMibView)):
                    continue
                suffix = n[len(prefix):]
                if suffix.isdigit():
                    out[int(suffix)] = val
            if len(out) >= self.MAX_ROWS:
                break
        return out
