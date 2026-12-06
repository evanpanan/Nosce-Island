from uuid import uuid4

from fastapi.testclient import TestClient

from nosce.admin import password_hash
from nosce.main import create_app

from test_commerce import cfg


def test_all_three_clients_deliver_feedback_to_the_protected_inbox(tmp_path):
    password = "test-only-password-strong"
    settings = cfg(tmp_path, admin_password_hash=password_hash(password))
    with TestClient(create_app(settings, run_workers=False), base_url="https://nosce.test") as client:
        assert client.get("/admin/api/feedback").status_code == 401
        for device in ("mac", "ios", "android"):
            payload = {"id": str(uuid4()), "platform": device, "version": "0.9.2-beta.19",
                       "message": f"Feedback from {device}\n<plain text>", "contact": "optional"}
            response = client.post("/v1/feedback", json=payload)
            assert response.status_code == 201
            assert response.json() == {"id": payload["id"]}
            assert client.post("/v1/feedback", json=payload).status_code == 201
            assert client.post("/v1/feedback", json={**payload, "message": "Different"}).status_code == 409

        assert client.post("/v1/feedback", json={**payload, "id": str(uuid4()), "message": "x" * 1201}).status_code == 422
        assert client.post("/v1/feedback", json={**payload, "id": str(uuid4()), "platform": "web"}).status_code == 422

        session = client.post("/admin/api/login", json={"username": "admin", "password": password})
        csrf = {"X-CSRF-Token": session.json()["csrf"]}
        items = client.get("/admin/api/feedback").json()
        assert len(items["items"]) == 3 and items["nextOffset"] is None
        assert {item["platform"] for item in items["items"]} == {"mac", "ios", "android"}
        for item in items["items"]:
            assert item["resolved"] is None and item["message"].endswith("<plain text>")
        match = client.get("/admin/api/feedback", params={"search": "ANDROID"}).json()["items"]
        assert len(match) == 1 and match[0]["contact"] == "optional"
        assert client.get("/admin/api/feedback", params={"search": "%"}).json()["items"] == []

        path = f"/admin/api/feedback/{match[0]['id']}"
        assert client.post(path, json={"resolved": True}).status_code == 403
        assert client.post(path, json={"resolved": True}, headers=csrf).json()["resolved"] is not None
        assert client.post(path, json={"resolved": False}, headers=csrf).json()["resolved"] is None
        assert client.post("/admin/api/feedback/" + str(uuid4()), json={"resolved": True}, headers=csrf).status_code == 404


def test_feedback_is_rate_limited_without_account_or_market_state(tmp_path):
    with TestClient(create_app(cfg(tmp_path), run_workers=False)) as client:
        for _ in range(12):
            result = client.post("/v1/feedback", json={"id": str(uuid4()), "platform": "ios", "message": "A suggestion"})
            assert result.status_code == 201
        blocked = client.post("/v1/feedback", json={"id": str(uuid4()), "platform": "ios", "message": "Another suggestion"})
        assert blocked.status_code == 429 and blocked.headers["Retry-After"] == "3600"


def test_public_admin_shell_survives_a_database_outage(tmp_path, monkeypatch):
    from nosce.postgres import DatabaseUnavailable, PostgresDB

    def unavailable(_):
        raise DatabaseUnavailable("Database temporarily unavailable")

    monkeypatch.setattr(PostgresDB, "connect", unavailable)
    settings = cfg(tmp_path, serverless=True, database="postgresql://user:fake@db.invalid/postgres")
    with TestClient(create_app(settings, run_workers=False)) as client:
        assert client.get("/healthz").status_code == 200
        assert "PRODUCT FEEDBACK" in client.get("/admin").text
        assert client.get("/admin/api/config").status_code == 200
        response = client.post("/v1/feedback", json={"id": str(uuid4()), "platform": "ios", "message": "Issue"})
        assert response.status_code == 503 and response.headers["Retry-After"] == "30"


def test_pooler_timeout_falls_back_on_the_same_supabase_host(monkeypatch):
    import psycopg

    from nosce.postgres import PostgresDB

    url = "postgresql://postgres.test:fake@aws-0-ap-southeast-1.pooler.supabase.com:6543/postgres"
    attempts = []
    connection = object()

    def connect(dsn, **options):
        assert dsn == url and options["prepare_threshold"] is None
        port = options.get("port")
        attempts.append(port)
        if port is None:
            raise psycopg.errors.ConnectionTimeout("fixture")
        return connection

    monkeypatch.setattr(psycopg, "connect", connect)
    db = PostgresDB(url)
    assert db.connect() is connection
    assert db.connect() is connection
    assert attempts == [None, 5432, 5432]
