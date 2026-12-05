"""Service-to-service authentication: every API call must carry X-Internal-Token."""
from __future__ import annotations

import hmac

from fastapi import Header, HTTPException, status

from app.core.config import get_settings


async def require_internal_token(x_internal_token: str | None = Header(default=None)) -> None:
    expected = get_settings().internal_token
    if not expected:
        # Fail closed: a collector without a configured token must not answer anyone.
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, detail="INTERNAL_API_TOKEN is not configured")
    if x_internal_token is None or not hmac.compare_digest(x_internal_token.encode(), expected.encode()):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, detail="Missing or invalid internal token")
