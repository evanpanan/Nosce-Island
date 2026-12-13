from fastapi.testclient import TestClient
import os
from uuid import uuid4
import pytest

from nosce.database import Store
from nosce.main import create_app
from nosce.models import now

from test_commerce import cfg


@pytest.mark.parametrize("use_postgres", [False, True])
@pytest.mark.parametrize("tier", ["pro", "plus"])
def test_verified_membership_purchase_and_shared_device_limit(tmp_path, use_postgres, tier):
    db = os.getenv("NOSCE_TEST_POSTGRES") if use_postgres else str(tmp_path / "state.sqlite")
    if not db:
        pytest.skip("Set NOSCE_TEST_POSTGRES for persistent integration tests")
    settings = cfg(tmp_path, database=db, serverless=use_postgres, nosce_link_url="https://nosce.example/island/connect",
                   nosce_bridge_key="membership-key-" * 3, island_payment_key="payment-key-" * 3)
    store = Store(settings.database, settings.token_key)
    client = TestClient(create_app(settings, injected_store=store, run_workers=False))

    def device():
        install, token = store.register()
        return install, {"Authorization": "Bearer " + token}

    devices = [device() for _ in range(5)]
    membership = {"Authorization": "Bearer " + settings.nosce_bridge_key}
    payments = {"Authorization": "Bearer " + settings.island_payment_key}
    assert client.get("/api/public/benefits").json() == {
        "nosceAvailable": True, "redeemAvailable": True, "deviceLimit": 4
    }
    assert client.get("/api/public/plans").json()["nosceMembership"] == {
        "includesIslandPro": True, "status": "available", "claimEnabled": True
    }
    subject = "known-nosce-user-" + uuid4().hex
    expired = {"subject": subject, "tier": None, "revision": 2}
    valid = {"subject": subject, "tier": tier, "valid_until": int(now()) + 3600, "revision": 1}
    from urllib.parse import parse_qs, urlsplit

    for index, (_, headers) in enumerate(devices):
        start = client.post("/v1/benefits/nosce/start", headers=headers, json={"label": f"Device {index}"})
        assert start.status_code == 200
        state = parse_qs(urlsplit(start.json()["url"]).query)["state"][0]
        claim = {**valid, "state": state}
        assert client.post("/internal/benefits/nosce", headers=payments, json=claim).status_code == 403
        assert client.post("/internal/benefits/nosce", headers=membership, json=claim).status_code == 200
        result = client.post("/v1/benefits/nosce/finish", headers=headers)
        assert result.status_code == (200 if index < 4 else 409), result.text
        assert client.get("/v1/me", headers=headers).json()["pro"] == (index < 4)

    owner = client.get("/v1/benefits", headers=devices[0][1]).json()["accounts"][0]
    remove = f"/v1/benefits/{owner['id']}/devices/{devices[1][0]}"
    assert client.delete(remove, headers=devices[4][1]).status_code == 404
    assert client.delete(remove, headers=devices[0][1]).status_code == 200
    assert client.post("/v1/benefits/nosce/finish", headers=devices[4][1]).status_code == 200
    assert not client.get("/v1/me", headers=devices[1][1]).json()["pro"]

    receipt = {"reference": "verified-order-" + uuid4().hex, "revision": 1, "status": "paid", "amount_cents": 3000, "currency": "USD"}
    assert client.post("/internal/benefits/payment", headers=membership, json=receipt).status_code == 403
    paid = client.post("/internal/benefits/payment", headers=payments, json=receipt)
    assert paid.status_code == 200
    code = paid.json()["code"]
    assert code.startswith("ISL-")
    assert client.post("/internal/benefits/payment", headers=payments, json=receipt).json()["code"] == code
    for index, (_, headers) in enumerate(devices):
        redeem = client.post("/v1/benefits/redeem", headers=headers, json={"label": f"Device {index}", "code": code})
        assert redeem.status_code == (200 if index < 4 else 409)
    redeemed = client.post("/v1/benefits/redeem", headers=devices[0][1], json={"label": "Same device", "code": code})
    assert redeemed.status_code == 200
    purchase = next(item for item in redeemed.json()["accounts"] if item["kind"] == "purchase")
    assert len(purchase["devices"]) == 4

    refund = {**receipt, "status": "refunded", "revision": 2}
    assert client.post("/internal/benefits/payment", headers=payments, json=refund).json()["code"] is None
    assert client.post("/internal/benefits/payment", headers=payments, json=receipt).json()["code"] is None
    assert client.get("/v1/me", headers=devices[0][1]).json()["pro"]
    assert not client.get("/v1/me", headers=devices[1][1]).json()["pro"]
    assert client.post("/internal/benefits/nosce", headers=membership, json=expired).status_code == 200
    assert client.post("/internal/benefits/nosce", headers=membership, json=valid).status_code == 200
    assert not client.get("/v1/me", headers=devices[0][1]).json()["pro"]
    store.close()


def test_unconfigured_integrations_leave_free_service_available(tmp_path):
    settings = cfg(tmp_path)
    store = Store(settings.database, settings.token_key)
    _, token = store.register()
    headers = {"Authorization": "Bearer " + token}
    client = TestClient(create_app(settings, injected_store=store, run_workers=False))
    assert client.get("/api/public/benefits").json() == {
        "nosceAvailable": False, "redeemAvailable": False, "deviceLimit": 4
    }
    assert client.post("/v1/benefits/nosce/start", headers=headers, json={"label": "Mac"}).status_code == 503
    assert not client.get("/v1/me", headers=headers).json()["pro"]
    store.close()
