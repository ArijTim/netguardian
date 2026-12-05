"""NetGuardian python-monitoring — stateless collectors (ICMP, SNMP, discovery) for monitoring-service."""
from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from dataclasses import dataclass, field

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from app.api.routes import api, health_router
from app.analyzers.engine import AnomalyEngine
from app.collectors.icmp import IcmpCollector
from app.collectors.snmp import SnmpCollector
from app.core.config import get_settings
from app.core.logging import configure_logging
from app.discovery.scanner import DiscoveryManager

log = logging.getLogger("netguardian")


@dataclass
class Services:
    icmp: IcmpCollector
    snmp: SnmpCollector
    discovery: DiscoveryManager
    anomalies: AnomalyEngine = field(default_factory=AnomalyEngine)
    icmp_available: bool = False


def create_app(services: Services | None = None, self_test: bool = True) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        configure_logging()
        if not get_settings().internal_token:
            log.error("INTERNAL_API_TOKEN is not set: every API call will be refused")
        if self_test:
            app.state.services.icmp_available = await app.state.services.icmp.self_test()
            if not app.state.services.icmp_available:
                log.warning("ICMP sockets unavailable: set net.ipv4.ping_group_range or ICMP_PRIVILEGED=true with NET_RAW")
        yield

    app = FastAPI(title="NetGuardian python-monitoring", version=get_settings().version, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)  # internal service: no public docs
    if services is None:
        icmp, snmp = IcmpCollector(), SnmpCollector()
        services = Services(icmp=icmp, snmp=snmp, discovery=DiscoveryManager(icmp, snmp))
    app.state.services = services
    app.include_router(health_router)
    app.include_router(api)

    @app.exception_handler(RequestValidationError)
    async def validation(_: Request, exc: RequestValidationError) -> JSONResponse:
        # never echo the request body back (it may contain SNMP secrets)
        errors = [{"field": ".".join(str(p) for p in e.get("loc", [])[1:]), "message": e.get("msg", "")} for e in exc.errors()]
        return JSONResponse(status_code=422, content={"title": "Validation failed", "status": 422, "errors": errors})

    return app


app = create_app()
