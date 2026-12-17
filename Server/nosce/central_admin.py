"""Vercel cutover. Native clients keep the original anonymous feedback URL."""
import hmac
import secrets
import time

import httpx
from fastapi import HTTPException, Request
from fastapi.responses import RedirectResponse

from .feedback import FeedbackInput

DASHBOARD = "https://www.nosce.xyz/dashboard#island"
INTAKE = "https://www.nosce.xyz/api/island/feedback"


def mount_central_admin(app, key=None):
    secret = bytes.fromhex(key) if key else secrets.token_bytes(32)

    @app.get("/admin", include_in_schema=False)
    @app.get("/admin/", include_in_schema=False)
    async def dashboard():
        # Never append a legacy query, session or callback URL.
        return RedirectResponse(DASHBOARD, status_code=302, headers={
            "Cache-Control": "no-store", "Referrer-Policy": "no-referrer"})

    @app.post("/v1/feedback", status_code=201)
    async def feedback(value: FeedbackInput, request: Request):
        host = request.client.host if request.client else "unknown"
        # Short-lived opaque rate-limit hint, independent of account or device.
        bucket = hmac.digest(secret, f"feedback:{int(time.time()) // 86400}:{host}".encode(), "sha256").hex()
        try:
            async with httpx.AsyncClient(timeout=8, follow_redirects=False) as client:
                response = await client.post(INTAKE, json=value.model_dump(mode="json"),
                                             headers={"X-Island-Bucket": bucket})
            if response.status_code == 409:
                raise HTTPException(409, "Feedback identifier is already in use")
            if response.status_code == 429:
                raise HTTPException(429, "Too many feedback submissions", headers={"Retry-After": "3600"})
            if response.status_code == 201 and response.json() == {"id": str(value.id)}:
                return {"id": str(value.id)}
        except (httpx.HTTPError, ValueError):
            pass
        raise HTTPException(503, "Feedback temporarily unavailable", headers={"Retry-After": "30"})
