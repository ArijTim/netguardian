"""Environment-based configuration (no secrets in code)."""
from __future__ import annotations

import os
from dataclasses import dataclass, field


def _bool(name: str, default: bool) -> bool:
    v = os.environ.get(name)
    return default if v is None else v.strip().lower() in {"1", "true", "yes", "on"}


def _int(name: str, default: int) -> int:
    v = os.environ.get(name)
    return default if v is None or not v.strip() else int(v)


@dataclass(frozen=True)
class Settings:
    internal_token: str = field(default_factory=lambda: os.environ.get("INTERNAL_API_TOKEN", ""))
    # icmplib: unprivileged (datagram) sockets need net.ipv4.ping_group_range in the container;
    # privileged raw sockets need NET_RAW. Default unprivileged so the service runs as non-root.
    icmp_privileged: bool = field(default_factory=lambda: _bool("ICMP_PRIVILEGED", False))
    max_concurrent_probes: int = field(default_factory=lambda: _int("MAX_CONCURRENT_PROBES", 64))
    max_targets_per_request: int = field(default_factory=lambda: _int("MAX_TARGETS_PER_REQUEST", 256))
    discovery_allow_non_private: bool = field(default_factory=lambda: _bool("DISCOVERY_ALLOW_NON_PRIVATE", False))
    discovery_max_rate_pps: int = field(default_factory=lambda: _int("DISCOVERY_MAX_RATE_PPS", 50))
    history_size: int = field(default_factory=lambda: _int("HISTORY_SIZE", 120))
    log_level: str = field(default_factory=lambda: os.environ.get("LOG_LEVEL", "INFO"))
    version: str = "0.4.0"


_settings: Settings | None = None


def get_settings() -> Settings:
    global _settings
    if _settings is None:
        _settings = Settings()
    return _settings


def reset_settings() -> None:
    """Tests only: re-read the environment."""
    global _settings
    _settings = None
