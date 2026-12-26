import httpx
import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from nosce.public_candles import mount_candles


@pytest.fixture
def client(monkeypatch):
    import time
    now = int(time.time()*1000)
    def remote(req):
        params = req.url.params
        key = params.get("instId", "")
        action = req.url.path.split("/")[-1]
        data = {
            "instruments": [{"instId": "BTC-USDT", "state": "live"}, {"instId": "ETH-USDT", "state": "suspend"}],
            "ticker": [{"instId": key, "instType": "SPOT", "last": 3, "open24h": 2, "ts": now}],
            "funding-rate": [{"instId": key, "fundingRate": "-0.0002", "ts": now}],
            "open-interest-history": [[1000, 25, 3, 180000], [2000, 70, "NaN", 0]],
            "candles": [[t, 2, 4, 1, 3, 50, 5] for t in (3000, 2000)],
            "history-candles": [[t, 2, 4, 1, 3, 50, 5] for t in (2000, 1000)],
        }
        if action == "info":
            return httpx.Response(200, json=[{"universe":[{"name":"BTC"}]}, [{"openInterest":"42", "funding":"0"}]])
        if action == "premiumIndex":
            return httpx.Response(503)
        if action == "openInterestHist":
            return httpx.Response(200, json=[dict(symbol="BTCUSDT",sumOpenInterest="30",timestamp=3000)])
        if action == "history-candles":
            assert params["after"] == "2000" and params["bar"] == "1Dutc"
        return httpx.Response(200, json={"code":"0", "data":data[action]})

    factory = httpx.AsyncClient
    monkeypatch.setattr(httpx, "AsyncClient", lambda **kw: factory(transport=httpx.MockTransport(remote), **kw))
    app = FastAPI()
    mount_candles(app)
    with TestClient(app) as session:
        yield session


def test_spot_swap_and_volume_units(client):
    assert client.get("/api/public/okx-markets").json() == ["BTC-USDT"]
    path = "/api/public/candles?interval=1d&market=okx&symbol=BTC-USDT"
    assert client.get(path).json()["bars"][0] == [2000, 2, 4, 1, 3, 50]
    assert client.get(path+"-SWAP&before=2000").json()["bars"] == [[1000, 2, 4, 1, 3, 5]]
    assert client.get(path+"-FUTURES").status_code == 400
    q = "/api/public/chart-quotes?market=okx&symbols=BTC-USDT"
    assert client.get(q).json()["BTC-USDT"]["price"] == 3
    assert client.get(q+"-SWAP").status_code == 503


def test_stats_do_not_fabricate_missing_fields(client):
    path = "/api/public/contract-stats?interval=4h&market="
    assert client.get(path+"okx&symbol=BTC-USDT").status_code == 400
    swap = client.get(path+"okx&symbol=BTC-USDT-SWAP").json()
    assert swap["oi"] == [[1000,3]] and swap["funding"] == -.0002
    bn = client.get(path+"bn&symbol=BTCUSDT").json()
    assert bn["oi"] == [[3000,30]] and bn["funding"] is None
    hl = client.get(path+"crypto&symbol=BTC").json()
    assert hl["oi"][0][1] == 42 and hl["funding"] == 0
