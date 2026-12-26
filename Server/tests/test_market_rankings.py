import asyncio

import httpx

from nosce.market_rankings import MarketRankings, binance_rows, canonical_caps, hyperliquid_rows, numeric_value


def test_known_coin_identity_wins_and_unknown_collisions_are_skipped():
    directory = [{"symbol": symbol} for symbol in ["BTC", "BTC", "SOL", "PAIR", "PAIR", "SMALL"]]
    caps = canonical_caps(directory, [
        {"symbol": "BTC", "nameid": "other-bitcoin", "market_cap_usd": 900},
        {"symbol": "BTC", "nameid": "bitcoin", "market_cap_usd": "120"},
        {"symbol": "SOL", "nameid": "solana", "market_cap_usd": 70},
        {"symbol": "PAIR", "nameid": "one", "market_cap_usd": 50},
        {"symbol": "SMALL", "market_cap_usd": "nan"},
    ])
    assert caps == {"BTC": 120, "SOL": 70}
    assert numeric_value(0, allow_zero=True) == 0
    assert numeric_value(False, allow_zero=True) is None


def test_contract_turnover_preserves_venue_and_does_not_infer_equity_caps():
    def response(request):
        if request.url.host == "fapi.binance.com":
            if request.url.path.endswith("exchangeInfo"):
                return httpx.Response(200, json={"symbols": [
                    {"symbol": "BTCUSDT", "baseAsset": "BTC", "underlyingType": "COIN",
                     "status": "TRADING", "contractType": "PERPETUAL", "quoteAsset": "USDT"},
                    {"symbol": "AAPLUSDT", "baseAsset": "AAPL", "underlyingType": "EQUITY",
                     "status": "TRADING", "contractType": "TRADIFI_PERPETUAL", "quoteAsset": "USDT"},
                ]})
            return httpx.Response(200, json=[{"symbol": "BTCUSDT", "quoteVolume": "45"},
                                             {"symbol": "AAPLUSDT", "quoteVolume": "15"}])
        import json
        request_data = json.loads(request.content)
        if request_data["type"] == "perpDexs":
            return httpx.Response(200, json=[None, {"name": "xyz"}, {"name": "broken"}])
        if request_data["dex"] == "broken":
            return httpx.Response(503)
        pair = "BTC" if not request_data["dex"] else "AAPL"
        return httpx.Response(200, json=[{"universe": [{"name": pair}]}, [{"dayNtlVlm": "12.5"}]])

    async def check():
        async with httpx.AsyncClient(transport=httpx.MockTransport(response)) as client:
            hyperliquid, binance = await asyncio.gather(hyperliquid_rows(client), binance_rows(client))
        assert hyperliquid == {"hl:BTC": ("BTC", 12.5), "hl:xyz:AAPL": (None, 12.5)}
        assert binance == {"bn:BTCUSDT": ("BTC", 45), "bn:AAPLUSDT": (None, 15)}

    asyncio.run(check())


def test_ranking_snapshot_serves_cached_data_for_each_venue(monkeypatch):
    async def caps(client): return {"BTC": 90}
    async def hyperliquid(client): return {"hl:BTC": ("BTC", 12), "hl:xyz:TEST": (None, 0)}
    async def binance(client): return {"bn:BTCUSDT": ("BTC", 42), "bn:TESTUSDT": (None, None)}
    monkeypatch.setattr("nosce.market_rankings.coinlore_caps", caps)
    monkeypatch.setattr("nosce.market_rankings.hyperliquid_rows", hyperliquid)
    async def okx(client): return {}
    monkeypatch.setattr("nosce.market_rankings.okx_rows", okx)
    monkeypatch.setattr("nosce.market_rankings.binance_rows", binance)

    async def check():
        service = MarketRankings()
        result = await service.snapshot()
        assert result["marketCap"] == {"hl:BTC": 90, "bn:BTCUSDT": 90}
        assert result["turnover"] == {"hl:BTC": 12, "hl:xyz:TEST": 0, "bn:BTCUSDT": 42}
        assert await service.snapshot() == result

    asyncio.run(check())


def test_okx_rankings_separate_spot_and_swap_units():
    from nosce.market_rankings import okx_rows

    def response(request):
        rows = ([{"instId": "BTC-USDT", "volCcy24h": "250"}, {"instId": "BTC-EUR"}]
                if request.url.params["instType"] == "SPOT" else
                [{"instId": "BTC-USDT-SWAP", "volCcy24h": "5"},
                 {"instId": "ETH-USDT-SWAP", "volCcyQuote24h": "90"}])
        return httpx.Response(200, json={"code": "0", "data": rows})

    async def check():
        async with httpx.AsyncClient(transport=httpx.MockTransport(response)) as client:
            assert await okx_rows(client) == {
                "okx:BTC-USDT": ("BTC", 250), "okx:BTC-USDT-SWAP": ("BTC", None),
                "okx:ETH-USDT-SWAP": ("ETH", 90),
            }

    asyncio.run(check())
