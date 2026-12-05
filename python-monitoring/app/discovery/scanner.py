"""Authorized, rate-limited discovery: ICMP echo sweep + optional SNMP system-group GET.

Defence in depth: device-service already enforces the approved range; the collector re-checks that the range
is private (unless explicitly allowed) and at most a /22, and paces probes at the requested rate.
No port scanning, no credential guessing — only the credential the administrator selected.
"""
from __future__ import annotations

import asyncio
import ipaddress
import logging
import socket
from dataclasses import dataclass, field
from uuid import UUID

from app.collectors.icmp import IcmpCollector
from app.collectors.snmp import SnmpCollector
from app.core.config import get_settings
from app.schemas.models import DiscoveredHost, DiscoveryJobStatus, DiscoveryStartRequest, IcmpCheckRequest, IcmpTarget

log = logging.getLogger(__name__)

MIN_PREFIX = 22
_ENTERPRISES = {  # IANA private enterprise numbers seen in sysObjectID
    "9": "Cisco", "11": "HPE", "2636": "Juniper", "12356": "Fortinet", "25461": "Palo Alto Networks", "14988": "MikroTik",
    "8072": "net-snmp", "311": "Microsoft", "674": "Dell", "41112": "Ubiquiti", "6876": "VMware", "30065": "Arista", "47196": "HPE Aruba",
}


class RangeRefused(ValueError):
    pass


def validate_range(cidr: str, allow_non_private: bool) -> ipaddress.IPv4Network:
    try:
        net = ipaddress.ip_network(cidr.strip(), strict=False)
    except ValueError as e:
        raise RangeRefused("invalid CIDR") from e
    if net.version != 4:
        raise RangeRefused("only IPv4 ranges are supported")
    if net.prefixlen < MIN_PREFIX:
        raise RangeRefused(f"range too large (max /{MIN_PREFIX})")
    if not allow_non_private and not net.is_private:
        raise RangeRefused("public ranges are refused")
    if net.is_loopback or net.is_multicast or net.is_link_local or net.is_unspecified:
        raise RangeRefused("special-purpose range refused")
    return net


def hosts_of(net: ipaddress.IPv4Network) -> list[str]:
    return [str(h) for h in (net.hosts() if net.prefixlen < 31 else net)]


def guess_type(sys_object_id: str | None, sys_descr: str | None) -> tuple[str | None, str | None, str | None]:
    """(vendor, device type, confidence) from SNMP identity; None when there is not enough information."""
    vendor = None
    if sys_object_id and sys_object_id.startswith("1.3.6.1.4.1."):
        vendor = _ENTERPRISES.get(sys_object_id.split(".")[6])
    d = (sys_descr or "").lower()
    rules = [
        (("fortigate", "pan-os", "asa ", "firewall", "pfsense", "opnsense"), "FIREWALL"),
        (("catalyst", "switch", "procurve", "aruba", "nexus", "ex2", "ex3"), "SWITCH"),
        (("router", "ios-xe", "ios xe", "routeros", "junos", "isr"), "ROUTER"),
        (("unifi", "access point", " ap ", "wap"), "ACCESS_POINT"),
        (("vmware", "virtual machine", "kvm", "qemu", "hyper-v"), "VIRTUAL_MACHINE"),
        (("windows server", "poweredge", "proliant"), "SERVER"),
        (("linux",), "LINUX_HOST"),
    ]
    for keys, kind in rules:
        if any(k in d for k in keys):
            return vendor, kind, "HIGH" if vendor else "MEDIUM"
    if vendor:
        return vendor, None, None
    return None, None, None


@dataclass
class Job:
    req: DiscoveryStartRequest
    total: int
    scanned: int = 0
    status: str = "RUNNING"
    hosts: list[DiscoveredHost] = field(default_factory=list)
    error: str | None = None
    task: asyncio.Task | None = None

    def snapshot(self) -> DiscoveryJobStatus:
        return DiscoveryJobStatus(job_id=self.req.job_id, status=self.status, total_hosts=self.total, scanned_hosts=self.scanned,
                                  hosts=list(self.hosts), error=self.error)


class DiscoveryManager:
    MAX_JOBS_KEPT = 50

    def __init__(self, icmp: IcmpCollector, snmp: SnmpCollector) -> None:
        self._icmp, self._snmp = icmp, snmp
        self._jobs: dict[UUID, Job] = {}

    def start(self, req: DiscoveryStartRequest) -> DiscoveryJobStatus:
        settings = get_settings()
        net = validate_range(req.cidr, settings.discovery_allow_non_private)
        if any(j.status == "RUNNING" for j in self._jobs.values()):
            raise RangeRefused("a discovery job is already running")
        if req.job_id in self._jobs:
            return self._jobs[req.job_id].snapshot()
        rate = max(1, min(req.rate_pps, settings.discovery_max_rate_pps))
        targets = hosts_of(net)
        job = Job(req=req, total=len(targets))
        self._jobs[req.job_id] = job
        job.task = asyncio.create_task(self._run(job, targets, rate))
        self._trim()
        log.info("discovery started", extra={"job_id": str(req.job_id)})
        return job.snapshot()

    def get(self, job_id: UUID) -> DiscoveryJobStatus | None:
        job = self._jobs.get(job_id)
        return job.snapshot() if job else None

    def cancel(self, job_id: UUID) -> bool:
        job = self._jobs.get(job_id)
        if job and job.status == "RUNNING" and job.task:
            job.task.cancel()
            job.status = "CANCELLED"
            return True
        return False

    async def _run(self, job: Job, targets: list[str], rate: int) -> None:
        try:
            interval = 1.0 / rate
            pending: set[asyncio.Task] = set()
            for ip in targets:
                pending.add(asyncio.create_task(self._probe(job, ip)))
                await asyncio.sleep(interval)  # paced launch = at most `rate` new probes per second
                pending = {t for t in pending if not t.done()}
            if pending:
                await asyncio.gather(*pending, return_exceptions=True)
            job.status = "COMPLETED"
        except asyncio.CancelledError:
            job.status = "CANCELLED"
        except Exception as e:  # pragma: no cover - defensive
            job.status, job.error = "FAILED", type(e).__name__
            log.exception("discovery failed", extra={"job_id": str(job.req.job_id)})

    async def _probe(self, job: Job, ip: str) -> None:
        try:
            res = (await self._icmp.check(IcmpCheckRequest(targets=[IcmpTarget(device_id=job.req.job_id, ip=ip)], count=1,
                                                           timeout_ms=job.req.timeout_ms)))[0]
            if not res.reachable:
                return
            host = DiscoveredHost(ip=ip, rtt_ms=res.rtt_avg_ms, hostname=await _reverse_dns(ip))
            if job.req.snmp is not None:
                await self._identify(host, job)
            job.hosts.append(host)
        finally:
            job.scanned += 1

    async def _identify(self, host: DiscoveredHost, job: Job) -> None:
        from app.schemas.models import SnmpCollectRequest

        r = await self._snmp.collect(SnmpCollectRequest(device_id=job.req.job_id, ip=host.ip, timeout_ms=min(job.req.timeout_ms * 2, 5000),
                                                        retries=0, profile=["system"], credential=job.req.snmp))
        if r.success and r.system:
            host.sys_name = r.system.sys_name
            host.sys_descr = r.system.sys_descr
            host.sys_object_id = r.system.sys_object_id
            host.vendor, host.suggested_type, host.type_confidence = guess_type(r.system.sys_object_id, r.system.sys_descr)

    def _trim(self) -> None:
        done = [k for k, j in self._jobs.items() if j.status != "RUNNING"]
        for k in done[: max(0, len(self._jobs) - self.MAX_JOBS_KEPT)]:
            self._jobs.pop(k, None)


async def _reverse_dns(ip: str, timeout: float = 0.5) -> str | None:
    loop = asyncio.get_running_loop()
    try:
        name, _, _ = await asyncio.wait_for(loop.run_in_executor(None, socket.gethostbyaddr, ip), timeout)
        return name[:255]
    except Exception:
        return None

