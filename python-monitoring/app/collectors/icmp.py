"""ICMP echo probes with icmplib (async). Concurrency is bounded; one failed host never fails the batch."""
from __future__ import annotations

import asyncio
import logging
import time
from collections import defaultdict, deque
from datetime import datetime, timezone
from typing import Awaitable, Callable
from uuid import UUID

from app.core.config import get_settings
from app.schemas.models import IcmpCheckRequest, IcmpResult, IcmpTarget

log = logging.getLogger(__name__)

# Pluggable for tests: (address, count, interval_s, timeout_s, privileged) -> icmplib-like Host
PingFn = Callable[..., Awaitable[object]]


async def _icmplib_ping(address: str, count: int, interval: float, timeout: float, privileged: bool):
    from icmplib import async_ping  # imported lazily: tests run without network access

    return await async_ping(address, count=count, interval=interval, timeout=timeout, privileged=privileged)


class IcmpCollector:
    def __init__(self, ping: PingFn | None = None) -> None:
        self._ping = ping or _icmplib_ping
        self._history: dict[UUID, deque[IcmpResult]] = defaultdict(lambda: deque(maxlen=get_settings().history_size))

    async def check(self, req: IcmpCheckRequest) -> list[IcmpResult]:
        settings = get_settings()
        sem = asyncio.Semaphore(settings.max_concurrent_probes)

        async def one(t: IcmpTarget) -> IcmpResult:
            async with sem:
                return await self._probe(t, req.count, req.interval_ms / 1000, req.timeout_ms / 1000, settings.icmp_privileged)

        results = await asyncio.gather(*(one(t) for t in req.targets))
        for r in results:
            self._history[r.device_id].append(r)
        return list(results)

    async def _probe(self, t: IcmpTarget, count: int, interval: float, timeout: float, privileged: bool) -> IcmpResult:
        started = datetime.now(timezone.utc)
        t0 = time.monotonic()
        try:
            host = await self._ping(t.ip, count=count, interval=interval, timeout=timeout, privileged=privileged)
            received = int(getattr(host, "packets_received", 0))
            sent = int(getattr(host, "packets_sent", count)) or count
            alive = received > 0
            return IcmpResult(
                device_id=t.device_id, ip=t.ip, reachable=alive, packets_sent=sent, packets_received=received,
                packet_loss_pct=round(100.0 * (sent - received) / sent, 2),
                rtt_min_ms=round(float(host.min_rtt), 3) if alive else None,
                rtt_avg_ms=round(float(host.avg_rtt), 3) if alive else None,
                rtt_max_ms=round(float(host.max_rtt), 3) if alive else None,
                started_at=started, duration_ms=int((time.monotonic() - t0) * 1000),
                error=None if alive else f"No reply within {int(timeout * 1000)} ms",
            )
        except Exception as e:  # SocketPermissionError, name resolution, network unreachable...
            log.warning("ICMP probe failed", extra={"device_id": str(t.device_id)}, exc_info=False)
            return IcmpResult(
                device_id=t.device_id, ip=t.ip, reachable=False, packets_sent=count, packets_received=0, packet_loss_pct=100.0,
                started_at=started, duration_ms=int((time.monotonic() - t0) * 1000), error=f"{type(e).__name__}: {e}"[:300],
            )

    def history(self, device_id: UUID) -> list[IcmpResult]:
        return list(self._history.get(device_id, ()))

    async def self_test(self) -> bool:
        """True when ICMP sockets can be opened (permissions); probes localhost once."""
        try:
            host = await self._ping("127.0.0.1", count=1, interval=0.05, timeout=1, privileged=get_settings().icmp_privileged)
            return bool(getattr(host, "packets_received", 0))
        except Exception:
            return False
