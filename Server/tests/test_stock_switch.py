import hashlib
import hmac
import json
from dataclasses import replace

import httpx
import pytest
from fastapi.testclient import TestClient

from nosce.config import Settings
from nosce.database import Store
from nosce.longbridge import symbols, snapshot, instrument
from nosce.main import create_app
from nosce.models import now
from nosce.providers import MarketHub
from test_commerce import cfg

HK = "stock:HKEX:0700"
US = "stock:NASDAQ:AAPL"
LISTINGS = [
    dict(symbol="700.HK", exchange="SEHK", board="HKEquity", currency="HKD", name_cn="腾讯控股"),
    dict(symbol="AAPL.US", exchange="NASD", board="USMain", currency="USD", name_cn="苹果"),
]


def test_explicit_mode_never_falls_back_to_personal_or_paid_feed(monkeypatch):
    monkeypatch.setenv("STOCK_QUOTE_PROVIDER", "off")
    settings = replace(Settings.from_env(), td_display_rights=True, td_key="paid", td_hk_delay=900,
                       alpaca_key="key", alpaca_secret="secret", alpaca_personal_user="private",
                       longbridge_key="key", longbridge_secret="secret", longbridge_token="token",
                       stock_test_user="private")
    assert not settings.stocks_enabled
    assert replace(settings, stock_provider="longbridge", stock_test_user="").active_stock_provider == "off"
    assert replace(settings, stock_provider="longbridge", longbridge_token="").active_stock_provider == "off"
    assert replace(settings, stock_provider="twelvedata", td_display_rights=False).active_stock_provider == "off"
    assert replace(settings, stock_provider="twelvedata").active_stock_provider == "twelvedata"
    assert replace(settings, stock_provider="auto").active_stock_provider == "alpaca"
    assert symbols("700.HK, 00700.hk,AAPL.US") == ["700.HK", "AAPL.US"]
    with pytest.raises(ValueError):
        symbols("cash:700.HK")


def test_private_provider_and_switch_to_delayed_public_snapshots(tmp_path):
    base = cfg(tmp_path)
    store = Store(":memory:", base.token_key)
    install, token = store.register()
    _, other_token = store.register()
    private = replace(base, stock_provider="longbridge", stock_test_user=store.user(install)["id"],
                      longbridge_symbols="0700.HK,AAPL.US", longbridge_key="sample-key",
                      longbridge_secret="sample-secret", longbridge_token="sample-token")
    hub = MarketHub(private, store)
    requests = []

    def upstream(req):
        requests.append(req.url.path)
        assert req.url.host == "openapi.longbridge.com" and req.method == "POST"
        assert not req.url.query and req.headers["authorization"] == "sample-token"
        assert req.headers["x-api-key"] == "sample-key"
        names = "authorization;x-api-key;x-timestamp"
        fields = "".join(f"{k}:{req.headers[k]}\n" for k in names.split(";"))
        canonical = "|".join(["POST", req.url.path, "", fields, names, hashlib.sha1(req.content).hexdigest()])
        msg = "HMAC-SHA256|" + hashlib.sha1(canonical.encode()).hexdigest()
        sig = hmac.new(b"sample-secret", msg.encode(), "sha256").hexdigest()
        assert req.headers["x-api-signature"] == f"HMAC-SHA256 SignedHeaders={names}, Signature={sig}"
        assert json.loads(req.content) == {"symbol": ["700.HK", "AAPL.US"]}
        if req.url.path == "/v1/quote/static-info":
            data = {"secu_static_info": LISTINGS + [dict(LISTINGS[1], symbol="TSLA.US")]}
        else:
            assert req.url.path == "/v1/quote/quotes"
            data = {"secu_quote": [dict(symbol=r["symbol"], timestamp=str(int(now())-3),
                last_done="101.00", prev_close="100", post_market_quote={"last_done": "999"}) for r in LISTINGS]}
        return httpx.Response(200, json={"code": 0, "data": data})

    hub.client = httpx.AsyncClient(transport=httpx.MockTransport(upstream))
    app = create_app(private, injected_store=store, injected_hub=hub, run_workers=False)
    me = {"Authorization": "Bearer " + token}
    other = {"Authorization": "Bearer " + other_token}
    both = {"symbols": [HK, US]}
    single = {"symbols": [HK]}
    with TestClient(app, base_url="https://test") as c:
        assert c.get("/v1/catalog?stock_ids=true", headers=other).json()["stockIds"] == []
        assert c.post("/v1/quotes", headers=other, json=both).status_code == 403
        assert c.post("/v1/widget-access", headers=other, json=single).status_code == 403
        assert not requests
        assert c.get("/v1/catalog?stock_ids=true", headers=me).json()["stockIds"] == [HK, US]
        response = c.post("/v1/quotes", headers=me, json=both)
        assert "sample-" not in response.text
        rows = response.json()["quotes"]
        assert [(r["id"], r["source"], r["currency"]) for r in rows] == [
            (HK, "Longbridge · HKEX", "HKD"), (US, "Longbridge · NASDAQ", "USD")]
        assert all(r["price"] == 101 and r["change"] == pytest.approx(1) for r in rows)
        mixed = {"symbols": [HK, "stock:NASDAQ:MSFT", US]}
        partial = c.post("/v1/quotes", headers=me, json=mixed).json()
        assert partial["quotes"] == rows and partial["unavailable"] == ["stock:NASDAQ:MSFT"]
        grant = c.post("/v1/widget-access", headers=me, json=single).json()
        widget = {"Authorization": "Bearer " + grant["token"]}
        assert c.post("/v1/widget/quotes", headers=widget, json=single).json()["quotes"] == rows[:1]
        assert c.post("/v1/quotes", headers=other, json=both).status_code == 403
        assert len(requests) == 2
        app.state.runtime.base = replace(private, stock_provider="off")
        assert c.post("/v1/widget/quotes", headers=widget, json=single).status_code == 403
        assert c.post("/v1/quotes", headers=me, json=both).status_code == 503

        async def licensed(endpoint, params):
            hk = params["exchange"] == "HKEX"
            listing = dict(symbol="0700" if hk else "AAPL", exchange=params["exchange"],
                           currency="HKD" if hk else "USD")
            if endpoint == "stocks":
                return {"data": [] if params["exchange"] == "NYSE" else [listing]}
            return dict(listing, close="99", previous_close="100", timestamp=now()-901)

        hub.td_get = licensed
        app.state.runtime.base = replace(private, stock_provider="twelvedata", td_display_rights=True,
                                         td_key="test-key", td_us_delay=900, td_hk_delay=900)
        assert c.post("/v1/widget/quotes", headers=widget, json=single).status_code == 403
        public = c.post("/v1/quotes", headers=other, json=both).json()["quotes"]
        assert [r["id"] for r in public] == [HK, US]
        partial = c.post("/v1/quotes", headers=other, json=mixed).json()
        assert partial["quotes"] == public and partial["unavailable"] == ["stock:NASDAQ:MSFT"]
        assert all(r["delaySeconds"] == 900 and r["price"] == 99 for r in public)
        grant = c.post("/v1/widget-access", headers=me, json=single).json()
        assert grant["provider"] == "twelvedata"
        widget = {"Authorization": "Bearer " + grant["token"]}
        assert c.post("/v1/widget/quotes", headers=widget, json=single).json()["quotes"] == public[:1]
        assert len(requests) == 2


def test_private_feed_rejects_wrong_venue_wrong_asset_and_invalid_timestamps():
    with pytest.raises(ValueError):
        instrument(dict(LISTINGS[0], exchange="NASD"))
    with pytest.raises(ValueError):
        instrument(dict(LISTINGS[0], board="HKWarrant"))
    stock = instrument(LISTINGS[0])
    for ticker, stamp in [("AAPL.US", 100), ("700.HK", 0), ("700.HK", 110)]:
        with pytest.raises(ValueError):
            snapshot(stock, dict(symbol=ticker, timestamp=stamp, last_done="1.0"), 100)


def test_local_check_needs_no_island_credentials_and_reports_missing_symbols(monkeypatch, capsys):
    import asyncio
    from nosce.check_stocks import check

    monkeypatch.setenv("DATABASE_URL", "unused")
    monkeypatch.delenv("LONGBRIDGE_SYMBOLS", raising=False)
    monkeypatch.delenv("LONGBRIDGE_ACCESS_TOKEN", raising=False)
    monkeypatch.setenv("LONGBRIDGE_APP_KEY", "private-key")
    monkeypatch.setenv("LONGBRIDGE_APP_SECRET", "private-secret")
    available = LISTINGS.copy()

    def upstream(req):
        if req.url.path.endswith("static-info"):
            data = {"secu_static_info": LISTINGS}
        else:
            data = {"secu_quote": [dict(symbol=r["symbol"], timestamp=int(now()), last_done="88")
                                   for r in available]}
        return httpx.Response(200, json={"code": 0, "data": data})

    async def run():
        async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
            assert await check(client) == 2
            monkeypatch.setenv("LONGBRIDGE_ACCESS_TOKEN", "private-token")
            assert await check(client) == 0
            available.pop()
            assert await check(client) == 1

    asyncio.run(run())
    output = capsys.readouterr()
    assert "private-" not in output.out + output.err
    assert HK in output.out and US in output.out and "AAPL.US" in output.err
