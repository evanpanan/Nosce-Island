import time

import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient

from nosce.public_candles import mount_candles


def test_binance_fallback(monkeypatch):
    now = int(time.time()*1000)
    calls = []
    def upstream(req):
        assert req.url.host == "fapi.binance.com"
        calls.append(req.url)
        feed = req.url.path.rsplit("/", 1)[1]
        row = {"symbol":"ETHUSDT", "markPrice":"123.4", "time":now}
        if feed == "exchangeInfo":
            asset = dict(symbol="ETHUSDT", baseAsset="ETH", contractType="PERPETUAL",
                         quoteAsset="USDT", status="TRADING", underlyingType="COIN")
            data = {"symbols":[asset,dict(asset, status="DELIVERED")]}
        elif feed == "premiumIndex":
            data = row if "symbol" in req.url.params else [row,dict(row,time=now-100000),dict(row,markPrice="0")]
        else:
            data = [[60000,"1","2","1","2","4",119999]]
        return httpx.Response(200,json=data)
    factory = httpx.AsyncClient
    monkeypatch.setattr(httpx,"AsyncClient", lambda **kw: factory(transport=httpx.MockTransport(upstream),**kw))
    app = FastAPI()
    mount_candles(app)
    with TestClient(app) as web:
        def query(feed):
            return web.get("/api/public/binance?feed="+feed)
        assert len(query("exchangeInfo").json()["symbols"]) == 1
        assert query("premiumIndex&symbol=ETHUSDT").json()["markPrice"] == "123.4"
        assert len(query("premiumIndex").json()) == 1
        assert query("premiumIndex&symbol=BTCUSDT").status_code == 503
        for name in ["klines&interval=4h", "markPriceKlines&interval=1m&limit=1"]:
            assert query(name+"&symbol=ETHUSDT&startTime=60000&endTime=119999").json()[0][6] == 119999
            assert calls[-1].params["endTime"] == "119999"
        before = len(calls)
        for bad in ["account","../exchangeInfo","premiumIndex&symbol=ETH","klines&symbol=ETHUSDT&limit=70000"]:
            assert query(bad).status_code == 400
        assert len(calls) == before
