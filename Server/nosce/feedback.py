"""User-submitted product feedback and the authenticated operator inbox."""
from typing import Literal
from uuid import UUID

from fastapi import HTTPException, Query, Request
from pydantic import BaseModel, ConfigDict, Field

from .models import now

SCHEMA = """
CREATE TABLE IF NOT EXISTS product_feedback(
    id TEXT PRIMARY KEY, platform TEXT NOT NULL, version TEXT NOT NULL,
    message TEXT NOT NULL, contact TEXT NOT NULL,
    created DOUBLE PRECISION NOT NULL, resolved DOUBLE PRECISION
);
CREATE INDEX IF NOT EXISTS feedback_created ON product_feedback(created DESC, id DESC);
"""


class FeedbackInput(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    id: UUID
    platform: Literal["mac", "ios", "android"]
    version: str = Field(max_length=50, pattern=r"^[a-zA-Z0-9 .+()_-]*$", default="")
    message: str = Field(min_length=3, max_length=1200)
    contact: str = Field(max_length=120, default="")


class FeedbackStatus(BaseModel):
    model_config = ConfigDict(extra="forbid")
    resolved: bool


def mount_feedback_intake(app, store):
    @app.post("/v1/feedback", status_code=201)
    def submit(value: FeedbackInput, request: Request):
        host = request.client.host if request.client else "unknown"
        key = "feedback:" + store.digest(host)
        # Keep abuse limits separate from marketplace, administration and install registration.
        if not store.limit(key, 12, 3600):
            raise HTTPException(429, "Too many feedback submissions", headers={"Retry-After": "3600"})
        identifier = str(value.id)
        fields = (value.platform, value.version, value.message, value.contact)
        store.db.execute("""INSERT INTO product_feedback(id,platform,version,message,contact,created)
            VALUES(?,?,?,?,?,?) ON CONFLICT(id) DO NOTHING""", (identifier, *fields, now()))
        stored = store.db.execute(
            "SELECT platform,version,message,contact FROM product_feedback WHERE id=?", (identifier,)
        ).fetchone()
        if tuple(stored[key] for key in ("platform", "version", "message", "contact")) != fields:
            raise HTTPException(409, "Feedback identifier is already in use")
        return {"id": identifier}


def mount_feedback_inbox(app, store, session):
    @app.get("/admin/api/feedback")
    def inbox(request: Request, offset: int = Query(0, ge=0, le=100000), search: str = Query("", max_length=120)):
        session(request)
        needle = search.strip().lower()
        rows = store.db.execute("""SELECT id,platform,version,message,contact,created,resolved
            FROM product_feedback WHERE (lower(platform || ' ' || message || ' ' || contact) LIKE ? ESCAPE '!')
            ORDER BY created DESC,id DESC LIMIT 51 OFFSET ?""", ('%' + needle.replace('!', '!!').replace('%', '!%').replace('_', '!_') + '%', offset)).fetchall()
        return {"items": [dict(row) for row in rows[:50]], "nextOffset": offset + 50 if len(rows) == 51 else None}

    @app.post("/admin/api/feedback/{identifier}")
    def mark(identifier: UUID, value: FeedbackStatus, request: Request):
        session(request, csrf=True)
        resolved = now() if value.resolved else None
        record = store.db.execute("""UPDATE product_feedback SET resolved=?
            WHERE id=? RETURNING resolved""", (resolved, str(identifier))).fetchone()
        if record is None:
            raise HTTPException(404, "Feedback not found")
        return {"resolved": record["resolved"]}
