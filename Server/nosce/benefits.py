"""Island access from a verified Nosce account or fulfilled web order."""

import hashlib
import hmac
import secrets
import threading
from contextlib import contextmanager
from typing import Literal
from urllib.parse import urlencode

from fastapi import Header, HTTPException
from pydantic import BaseModel, ConfigDict, Field

from .models import now


SCHEMA = """
CREATE TABLE IF NOT EXISTS benefit_accounts (
    id TEXT PRIMARY KEY, kind TEXT NOT NULL, valid_until REAL,
    revision INTEGER NOT NULL, active INTEGER NOT NULL,
    code_hash TEXT UNIQUE, code_secret BLOB
);
CREATE TABLE IF NOT EXISTS benefit_devices (
    account TEXT NOT NULL REFERENCES benefit_accounts(id),
    install TEXT NOT NULL REFERENCES installs(id) ON DELETE CASCADE,
    label TEXT NOT NULL, activated REAL NOT NULL, slot INTEGER NOT NULL CHECK (slot BETWEEN 1 AND 4),
    PRIMARY KEY (account, install), UNIQUE (account, slot)
);
CREATE INDEX IF NOT EXISTS benefit_install_devices ON benefit_devices(install);
CREATE TABLE IF NOT EXISTS benefit_logins (
    state_hash TEXT PRIMARY KEY, install TEXT NOT NULL UNIQUE REFERENCES installs(id) ON DELETE CASCADE,
    account TEXT REFERENCES benefit_accounts(id), expires REAL NOT NULL, label TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS benefit_login_expiry ON benefit_logins(expires);
"""

DEVICE_LIMIT = 4
LOGIN_SECONDS = 600
ACCESS_CACHE_SECONDS = 86_400


def active_until(store, installs, timestamp):
    """Web and Nosce benefits remain independently revocable from Apple purchases."""
    if not installs:
        return {}
    marks = ",".join("?" for _ in installs)
    rows = store.db.execute(
        f"""SELECT devices.install, MAX(CASE WHEN accounts.valid_until IS NULL OR accounts.valid_until>?
                 THEN ? ELSE accounts.valid_until END) AS expiry
            FROM benefit_devices AS devices JOIN benefit_accounts AS accounts ON devices.account=accounts.id
            WHERE accounts.active=1 AND (accounts.valid_until IS NULL OR accounts.valid_until>?)
              AND devices.install IN ({marks}) GROUP BY devices.install""",
        (timestamp + ACCESS_CACHE_SECONDS, timestamp + ACCESS_CACHE_SECONDS, timestamp, *installs),
    )
    return {row["install"]: row["expiry"] for row in rows}


class Payload(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class Start(Payload):
    label: str = Field(min_length=1, max_length=60)


class Redeem(Start):
    code: str = Field(min_length=22, max_length=80)


class NosceEvent(Payload):
    subject: str = Field(min_length=1, max_length=200)
    tier: Literal["pro", "plus"] | None
    valid_until: int | None = Field(default=None, gt=0)
    revision: int = Field(ge=1, lt=2**31)
    state: str | None = Field(default=None, min_length=40, max_length=50)


class PaymentEvent(Payload):
    reference: str = Field(min_length=3, max_length=200)
    revision: int = Field(ge=1, lt=2**31)
    status: Literal["paid", "refunded"]
    amount_cents: Literal[3000]
    currency: Literal["USD"]


def mount_benefits(app, settings, store, authenticate):
    db = store.db
    key = bytes.fromhex(settings.token_key)
    lock = threading.RLock()

    @contextmanager
    def transaction():
        if store.is_postgres:
            with db.atomic():
                yield
            return
        # The local store uses a single autocommit connection.
        with lock:
            db.execute("BEGIN IMMEDIATE")
            try:
                yield
            except BaseException:
                db.rollback()
                raise
            else:
                db.commit()

    def identifier(namespace, value):
        return hmac.new(key, (namespace + ":" + value).encode(), hashlib.sha256).hexdigest()

    def options():
        return {
            "nosceAvailable": bool(settings.nosce_link_url and settings.nosce_bridge_key),
            "redeemAvailable": bool(settings.island_payment_key),
            "deviceLimit": DEVICE_LIMIT,
        }

    def authorize_provider(configured, authorization):
        if not configured:
            raise HTTPException(503, "Fulfillment is unavailable")
        if not authorization or not secrets.compare_digest(
            authorization.encode(), ("Bearer " + configured).encode()
        ):
            raise HTTPException(403, "Invalid fulfillment credentials")

    def link(account, install, label):
        assigned = db.execute(
            "SELECT slot FROM benefit_devices WHERE account=? AND install=?", (account, install)
        ).fetchone()
        if assigned:
            return
        allocated = {
            row["slot"] for row in db.execute("SELECT slot FROM benefit_devices WHERE account=?", (account,))
        }
        slot = next((number for number in range(1, DEVICE_LIMIT + 1) if number not in allocated), None)
        if slot is None:
            raise HTTPException(409, {"code": "device_limit", "limit": DEVICE_LIMIT})
        db.execute(
            "INSERT INTO benefit_devices(account,install,label,activated,slot) VALUES(?,?,?,?,?)",
            (account, install, label, now(), slot),
        )

    def summary(install):
        accounts = db.execute(
            """SELECT accounts.id, accounts.kind, accounts.active, accounts.valid_until
               FROM benefit_accounts AS accounts JOIN benefit_devices AS devices ON accounts.id=devices.account
               WHERE devices.install=? ORDER BY accounts.kind, accounts.id""",
            (install,),
        )
        timestamp = now()
        result = []
        for account in accounts:
            linked = db.execute(
                "SELECT install,label,activated FROM benefit_devices WHERE account=? ORDER BY slot",
                (account["id"],),
            )
            result.append({
                "id": account["id"], "kind": account["kind"],
                "active": bool(account["active"]) and (
                    account["valid_until"] is None or account["valid_until"] > timestamp
                ),
                "devices": [{
                    "id": item["install"], "label": item["label"],
                    "current": item["install"] == install,
                } for item in linked],
            })
        return {**options(), "accounts": result, "accessUntil": active_until(store, [install], timestamp).get(install)}

    @app.get("/api/public/benefits")
    async def public_options():
        return options()

    @app.get("/v1/benefits")
    async def status(authorization: str | None = Header(default=None)):
        return summary(authenticate(authorization))

    @app.post("/v1/benefits/nosce/start")
    async def start(value: Start, authorization: str | None = Header(default=None)):
        install = authenticate(authorization)
        if not options()["nosceAvailable"]:
            raise HTTPException(503, "Nosce sign-in is unavailable")
        if not store.admin_limit("nosce-link:" + install, 8, 600):
            raise HTTPException(429, "Too many sign-in attempts")
        state = secrets.token_urlsafe(32)
        expiry = now() + LOGIN_SECONDS
        with transaction():
            db.execute("DELETE FROM benefit_logins WHERE expires<? OR install=?", (now(), install))
            db.execute("INSERT INTO benefit_logins VALUES(?,?,NULL,?,?)",
                       (store.digest(state), install, expiry, value.label))
        query = urlencode({"state": state, "device": value.label})
        return {"url": settings.nosce_link_url + "?" + query, "expiresAt": expiry}

    @app.post("/internal/benefits/nosce")
    async def confirm(value: NosceEvent, authorization: str | None = Header(default=None)):
        authorize_provider(settings.nosce_bridge_key, authorization)
        if value.tier and value.valid_until is None:
            raise HTTPException(422, "Active membership requires a validity deadline")
        account = identifier("nosce", value.subject)
        with transaction():
            if value.state:
                pending = db.execute(
                    "SELECT * FROM benefit_logins WHERE state_hash=? AND expires>?",
                    (store.digest(value.state), now()),
                ).fetchone()
                if not pending or (pending["account"] and pending["account"] != account):
                    raise HTTPException(410, "Sign-in attempt expired")
            db.execute(
                """INSERT INTO benefit_accounts(id,kind,valid_until,revision,active) VALUES(?,?,?,?,?)
                   ON CONFLICT(id) DO UPDATE SET valid_until=excluded.valid_until,
                   revision=excluded.revision,active=excluded.active
                   WHERE benefit_accounts.revision<excluded.revision""",
                (account, "nosce", value.valid_until, value.revision, int(value.tier is not None)),
            )
            if value.state:
                db.execute("UPDATE benefit_logins SET account=? WHERE state_hash=?",
                           (account, store.digest(value.state)))
        return {"ok": True}

    @app.post("/v1/benefits/nosce/finish")
    async def finish(authorization: str | None = Header(default=None)):
        install = authenticate(authorization)
        with transaction():
            pending = db.execute(
                "SELECT * FROM benefit_logins WHERE install=? AND expires>?", (install, now())
            ).fetchone()
            if not pending or not pending["account"]:
                raise HTTPException(404, {"code": "signin_pending"})
            account = db.execute("SELECT * FROM benefit_accounts WHERE id=?", (pending["account"],)).fetchone()
            if not account["active"] or account["valid_until"] <= now():
                db.execute("DELETE FROM benefit_logins WHERE install=?", (install,))
                active = False
            else:
                link(account["id"], install, pending["label"])
                # A device can receive membership access from one Nosce account at a time.
                db.execute(
                    """DELETE FROM benefit_devices WHERE install=? AND account<>? AND
                       account IN (SELECT id FROM benefit_accounts WHERE kind='nosce')""",
                    (install, account["id"]),
                )
                db.execute("DELETE FROM benefit_logins WHERE install=?", (install,))
                active = True
        if not active:
            raise HTTPException(403, {"code": "membership_inactive"})
        return summary(install)

    @app.post("/internal/benefits/payment")
    async def fulfill(value: PaymentEvent, authorization: str | None = Header(default=None)):
        authorize_provider(settings.island_payment_key, authorization)
        account = identifier("order", value.reference)
        with transaction():
            previous = db.execute("SELECT * FROM benefit_accounts WHERE id=?", (account,)).fetchone()
            if not previous or previous["revision"] < value.revision:
                code = None
                if value.status == "paid" and (not previous or not previous["code_hash"]):
                    code = "ISL-" + secrets.token_hex(12).upper()
                db.execute(
                    """INSERT INTO benefit_accounts(id,kind,revision,active,code_hash,code_secret)
                       VALUES(?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET revision=excluded.revision,
                       active=excluded.active,code_hash=COALESCE(excluded.code_hash,benefit_accounts.code_hash),
                       code_secret=COALESCE(excluded.code_secret,benefit_accounts.code_secret)""",
                    (account, "purchase", value.revision, int(value.status == "paid"),
                     identifier("code", code) if code else None, store.seal(code, account) if code else None),
                )
            issued = db.execute("SELECT * FROM benefit_accounts WHERE id=?", (account,)).fetchone()
            result = store.unseal(issued["code_secret"], account) if issued["active"] and value.status == "paid" else None
        return {"code": result, "deviceLimit": DEVICE_LIMIT}

    @app.post("/v1/benefits/redeem")
    async def redeem(value: Redeem, authorization: str | None = Header(default=None)):
        install = authenticate(authorization)
        if not options()["redeemAvailable"]:
            raise HTTPException(503, "Code redemption is unavailable")
        if not store.admin_limit("benefit-redeem:" + install, 10, 600):
            raise HTTPException(429, "Too many redemption attempts")
        with transaction():
            account = db.execute(
                "SELECT id FROM benefit_accounts WHERE active=1 AND code_hash=?",
                (identifier("code", value.code.upper()),),
            ).fetchone()
            if not account:
                raise HTTPException(404, {"code": "invalid_redemption_code"})
            link(account["id"], install, value.label)
        return summary(install)

    @app.delete("/v1/benefits/{account}/devices/{device}")
    async def remove_device(account: str, device: str, authorization: str | None = Header(default=None)):
        install = authenticate(authorization)
        with transaction():
            if not db.execute(
                "SELECT 1 FROM benefit_devices WHERE account=? AND install=?", (account, install)
            ).fetchone():
                raise HTTPException(404, "Unknown benefit")
            db.execute("DELETE FROM benefit_devices WHERE account=? AND install=?", (account, device))
        return summary(install)
