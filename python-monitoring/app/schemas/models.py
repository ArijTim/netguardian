"""Request/response models — the REST contract with monitoring-service and device-service (docs/API_CONTRACTS.md)."""
from __future__ import annotations

import ipaddress
from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

CamelConfig = ConfigDict(populate_by_name=True, alias_generator=lambda s: "".join(
    w if i == 0 else w.capitalize() for i, w in enumerate(s.split("_"))))


class ApiModel(BaseModel):
    model_config = CamelConfig


def _ipv4(v: str) -> str:
    try:
        ip = ipaddress.ip_address(v.strip())
    except ValueError as e:
        raise ValueError("must be a valid IPv4 address") from e
    if ip.version != 4:
        raise ValueError("only IPv4 is supported")
    return str(ip)


# ------------------------------------------------------------------ ICMP
class IcmpTarget(ApiModel):
    device_id: UUID
    ip: str

    @field_validator("ip")
    @classmethod
    def _check_ip(cls, v: str) -> str:
        return _ipv4(v)


class IcmpCheckRequest(ApiModel):
    targets: list[IcmpTarget] = Field(min_length=1)
    count: int = Field(default=4, ge=1, le=20)
    timeout_ms: int = Field(default=1000, ge=100, le=10000)
    interval_ms: int = Field(default=200, ge=10, le=2000)


class IcmpResult(ApiModel):
    device_id: UUID
    ip: str
    reachable: bool
    packets_sent: int
    packets_received: int
    packet_loss_pct: float
    rtt_min_ms: float | None = None
    rtt_avg_ms: float | None = None
    rtt_max_ms: float | None = None
    started_at: datetime
    duration_ms: int
    error: str | None = None
    source: Literal["REAL", "SIMULATED"] = "REAL"


class IcmpCheckResponse(ApiModel):
    results: list[IcmpResult]


# ------------------------------------------------------------------ SNMP
AuthProtocol = Literal["MD5", "SHA", "SHA224", "SHA256", "SHA384", "SHA512"]
PrivProtocol = Literal["DES", "AES128", "AES192", "AES256"]


class SnmpCredential(ApiModel):
    version: Literal["V2C", "V3"]
    port: int = Field(default=161, ge=1, le=65535)
    community: str | None = None
    username: str | None = None
    security_level: Literal["NO_AUTH_NO_PRIV", "AUTH_NO_PRIV", "AUTH_PRIV"] | None = None
    auth_protocol: AuthProtocol | None = None
    auth_key: str | None = None
    priv_protocol: PrivProtocol | None = None
    priv_key: str | None = None

    @model_validator(mode="after")
    def check(self) -> "SnmpCredential":
        if self.version == "V2C" and not self.community:
            raise ValueError("community is required for SNMP v2c")
        if self.version == "V3":
            if not self.username:
                raise ValueError("username is required for SNMP v3")
            level = self.security_level or "AUTH_PRIV"
            if level != "NO_AUTH_NO_PRIV" and not (self.auth_protocol and self.auth_key and len(self.auth_key) >= 8):
                raise ValueError("auth protocol and an auth key of 8+ characters are required")
            if level == "AUTH_PRIV" and not (self.priv_protocol and self.priv_key and len(self.priv_key) >= 8):
                raise ValueError("privacy protocol and a privacy key of 8+ characters are required")
        return self

    def __repr__(self) -> str:  # never print secrets
        return f"SnmpCredential(version={self.version!r}, port={self.port})"

    __str__ = __repr__


class SnmpCollectRequest(ApiModel):
    device_id: UUID
    ip: str
    timeout_ms: int = Field(default=2000, ge=200, le=15000)
    retries: int = Field(default=1, ge=0, le=5)
    profile: list[Literal["system", "interfaces", "host"]] = Field(default_factory=lambda: ["system", "interfaces", "host"])
    credential: SnmpCredential

    @field_validator("ip")
    @classmethod
    def _check_ip(cls, v: str) -> str:
        return _ipv4(v)


class Counter(ApiModel):
    value: str  # decimal string: Counter64 does not fit in a JS number
    bits: Literal[32, 64]


class SnmpInterface(ApiModel):
    if_index: int
    name: str
    descr: str | None = None
    alias: str | None = None
    type: int | None = None
    mtu: int | None = None
    speed_bps: int | None = None
    mac: str | None = None
    admin_status: str = "UNKNOWN"
    oper_status: str = "UNKNOWN"
    counters: dict[str, Counter] = Field(default_factory=dict)
    counter_discontinuity_time: int | None = None


class SnmpSystem(ApiModel):
    sys_descr: str | None = None
    sys_object_id: str | None = None
    sys_name: str | None = None
    sys_up_time_ticks: int | None = None
    sys_location: str | None = None


class SnmpHost(ApiModel):
    cpu_util_pct: float | None = None
    mem_util_pct: float | None = None


class SnmpCollectResponse(ApiModel):
    device_id: UUID
    collected_at: datetime
    duration_ms: int
    success: bool
    source: Literal["REAL", "SIMULATED"] = "REAL"
    system: SnmpSystem | None = None
    interfaces: list[SnmpInterface] = Field(default_factory=list)
    host: SnmpHost | None = None
    unsupported: list[str] = Field(default_factory=list)
    error: str | None = None
    error_code: str | None = None


# ------------------------------------------------------------------ discovery
class DiscoveryStartRequest(ApiModel):
    job_id: UUID
    cidr: str
    timeout_ms: int = Field(default=1000, ge=100, le=10000)
    rate_pps: int = Field(default=20, ge=1, le=200)
    snmp: SnmpCredential | None = None


class DiscoveredHost(ApiModel):
    ip: str
    mac: str | None = None
    hostname: str | None = None
    rtt_ms: float | None = None
    sys_name: str | None = None
    sys_descr: str | None = None
    sys_object_id: str | None = None
    vendor: str | None = None
    suggested_type: str | None = None
    type_confidence: Literal["HIGH", "MEDIUM", "LOW"] | None = None


class DiscoveryJobStatus(ApiModel):
    job_id: UUID
    status: Literal["RUNNING", "COMPLETED", "FAILED", "CANCELLED"]
    total_hosts: int
    scanned_hosts: int
    hosts: list[DiscoveredHost] = Field(default_factory=list)
    error: str | None = None


# ------------------------------------------------------------------ anomaly detection
class SeriesPoint(ApiModel):
    ts: datetime
    value: float | None = None


class SeriesIn(ApiModel):
    device_id: UUID
    interface_id: UUID | None = None
    metric_key: str = Field(min_length=1, max_length=64)
    source: Literal["REAL", "SIMULATED"] = "REAL"
    points: list[SeriesPoint] = Field(max_length=20000)


class AnalysisRequest(ApiModel):
    series: list[SeriesIn] = Field(min_length=1, max_length=2000)
    methods: list[Literal["ZSCORE", "EWMA", "ISOLATION_FOREST"]] = Field(default_factory=lambda: ["ZSCORE", "EWMA", "ISOLATION_FOREST"])
    sensitivity: Literal["low", "medium", "high"] = "medium"
    min_points: int = Field(default=30, ge=10, le=10000)


class AnomalyOut(ApiModel):
    device_id: UUID
    interface_id: UUID | None = None
    metric_key: str
    method: Literal["ISOLATION_FOREST", "ZSCORE", "EWMA", "THRESHOLD", "AVAILABILITY_CHANGE"]
    observed_value: float
    baseline_value: float | None = None
    expected_low: float | None = None
    expected_high: float | None = None
    score: float | None = None
    severity: Literal["INFO", "WARNING", "HIGH", "CRITICAL"]
    detected_at: datetime
    direction: Literal["HIGH", "LOW"]
    fingerprint: str
    explanation: str
    source: Literal["REAL", "SIMULATED"] = "REAL"


class SkippedSeries(ApiModel):
    device_id: UUID
    interface_id: UUID | None = None
    metric_key: str
    reason: str


class AnalysisResponse(ApiModel):
    anomalies: list[AnomalyOut]
    skipped: list[SkippedSeries] = Field(default_factory=list)


class HealthResponse(ApiModel):
    status: str
    version: str
    icmp_available: bool
    simulation: bool = False
