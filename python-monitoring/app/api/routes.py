"""HTTP API (internal network only; every route except /health requires X-Internal-Token)."""
from __future__ import annotations

from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, status

from app.core.config import get_settings
from app.core.security import require_internal_token
from app.discovery.scanner import RangeRefused
from fastapi.concurrency import run_in_threadpool

from app.schemas.models import (AnalysisRequest, AnalysisResponse, AnomalyOut, DiscoveryJobStatus, DiscoveryStartRequest, HealthResponse, IcmpCheckRequest, IcmpCheckResponse,
                                IcmpResult, SnmpCollectRequest, SnmpCollectResponse)

health_router = APIRouter()
api = APIRouter(prefix="/api", dependencies=[Depends(require_internal_token)])


def _services(request: Request):
    return request.app.state.services


@health_router.get("/health", response_model=HealthResponse)
async def health(request: Request) -> HealthResponse:
    s = _services(request)
    return HealthResponse(status="ok", version=get_settings().version, icmp_available=s.icmp_available)


# ------------------------------------------------------------------ ICMP
@api.post("/monitoring/icmp/check", response_model=IcmpCheckResponse)
async def icmp_check(req: IcmpCheckRequest, request: Request) -> IcmpCheckResponse:
    if len(req.targets) > get_settings().max_targets_per_request:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, detail="too many targets in one request")
    return IcmpCheckResponse(results=await _services(request).icmp.check(req))


@api.get("/monitoring/icmp/history/{device_id}", response_model=list[IcmpResult])
async def icmp_history(device_id: UUID, request: Request) -> list[IcmpResult]:
    return _services(request).icmp.history(device_id)


# ------------------------------------------------------------------ SNMP
@api.post("/monitoring/snmp/collect", response_model=SnmpCollectResponse, response_model_exclude_none=False)
async def snmp_collect(req: SnmpCollectRequest, request: Request) -> SnmpCollectResponse:
    return await _services(request).snmp.collect(req)


@api.get("/monitoring/snmp/interfaces/{device_id}", response_model=SnmpCollectResponse)
async def snmp_last(device_id: UUID, request: Request) -> SnmpCollectResponse:
    last = _services(request).snmp.last(str(device_id))
    if last is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, detail="no SNMP collection for this device yet")
    return last


# ------------------------------------------------------------------ discovery
@api.post("/discovery/start", response_model=DiscoveryJobStatus, status_code=status.HTTP_202_ACCEPTED)
async def discovery_start(req: DiscoveryStartRequest, request: Request) -> DiscoveryJobStatus:
    try:
        return _services(request).discovery.start(req)
    except RangeRefused as e:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(e)) from e


@api.get("/discovery/jobs/{job_id}", response_model=DiscoveryJobStatus)
async def discovery_job(job_id: UUID, request: Request) -> DiscoveryJobStatus:
    job = _services(request).discovery.get(job_id)
    if job is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, detail="unknown discovery job")
    return job


@api.post("/discovery/jobs/{job_id}/cancel", status_code=status.HTTP_204_NO_CONTENT)
async def discovery_cancel(job_id: UUID, request: Request) -> None:
    _services(request).discovery.cancel(job_id)


# ------------------------------------------------------------------ anomaly detection
@api.post("/ai/anomalies/analyze", response_model=AnalysisResponse)
async def analyze(req: AnalysisRequest, request: Request) -> AnalysisResponse:
    # CPU-bound (pandas / scikit-learn): run in a worker thread so ICMP/SNMP requests keep flowing
    return await run_in_threadpool(_services(request).anomalies.analyze, req)


@api.get("/ai/anomalies/{device_id}", response_model=list[AnomalyOut])
async def last_anomalies(device_id: UUID, request: Request) -> list[AnomalyOut]:
    return _services(request).anomalies.last(device_id)
