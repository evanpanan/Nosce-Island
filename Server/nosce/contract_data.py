"""Read-only public market data. All prices and statistics stay venue-qualified."""
import asyncio
from math import isfinite
import re
import time

import httpx
from fastapi import HTTPException
from fastapi.responses import JSONResponse

OKX_SYMBOL = r"[A-Z0-9]{1,30}-USDT(?:-SWAP)?"
OKX_PERIOD = {"15m": "15m", "1h": "1H", "4h": "4H", "1d": "1Dutc", "1w": "1Wutc"}
ERRORS = (httpx.HTTPError, ValueError, TypeError, KeyError, IndexError, AttributeError, OverflowError)


def number(value):
    result = float(value)
    if not isfinite(result):
        raise ValueError("Non-finite market data")
    return result


def recent(stamp, seconds=90):
    return -10000 <= time.time() * 1000 - int(stamp) <= seconds * 1000


async def okx(client, path, **params):
    res = await client.get("https://www.okx.com/api/v5/" + path, params=params)
    payload = res.raise_for_status().json()
    if payload["code"] != "0" or not isinstance(payload["data"], list):
        raise ValueError("OKX unavailable")
    return payload["data"]


async def okx_quotes(client, symbols):
    async def tickers(kind):
        batch = [s for s in symbols if s.endswith("-SWAP") == (kind == "SWAP")]
        if not batch:
            return {}
        rows = await (okx(client, "market/ticker", instId=batch[0]) if len(batch) == 1
                      else okx(client, "market/tickers", instType=kind))
        result = {}
        for row in rows:
            try:
                name = row["instId"]
                if name not in batch or row["instType"] != kind or not recent(row["ts"]):
                    continue
                last, previous = number(row["last"]), number(row["open24h"])
                if min(last, previous) > 0:
                    result[name] = dict(price=last, previous=previous, ts=int(row["ts"]))
            except ERRORS:
                continue
        return result

    parts = await asyncio.gather(tickers("SPOT"), tickers("SWAP"), return_exceptions=True)
    result = {k: v for part in parts if isinstance(part, dict) for k, v in part.items()}
    if not result:
        raise ValueError("No fresh tickers")
    return result


async def hyper_stats(client, symbol):
    dex = symbol.rpartition(":")[0]
    res = await client.post("https://api.hyperliquid.xyz/info", json={"type": "metaAndAssetCtxs", "dex": dex})
    meta, contexts = res.raise_for_status().json()
    for asset, ctx in zip(meta["universe"], contexts, strict=True):
        name = asset["name"]
        if dex and ":" not in name:
            name = dex + ":" + name
        if name == symbol and not asset.get("isDelisted") and ctx:
            return ctx["funding"], [[int(time.time()*1000), ctx["openInterest"]]]
    raise ValueError("No active market")


async def funding(client, market, symbol):
    if market == "okx":
        row = (await okx(client, "public/funding-rate", instId=symbol))[0]
        if row["instId"] == symbol and recent(row["ts"], 600):
            return row["fundingRate"]
    else:
        res = await client.get("https://fapi.binance.com/fapi/v1/premiumIndex", params={"symbol": symbol})
        row = res.raise_for_status().json()
        if row["symbol"] == symbol and recent(row["time"]):
            return row["lastFundingRate"]
    raise ValueError("No fresh rate")


async def interest(client, market, symbol, interval):
    if market == "okx":
        rows = await okx(client, "rubik/stat/contracts/open-interest-history",
                         instId=symbol, period=OKX_PERIOD[interval], limit=100)
        return [(r[0], r[2]) for r in rows]
    res = await client.get("https://fapi.binance.com/futures/data/openInterestHist",
                           params={"symbol": symbol, "period": "1d" if interval == "1w" else interval, "limit": 200})
    return [(r["timestamp"], r["sumOpenInterest"]) for r in res.raise_for_status().json() if r["symbol"] == symbol]


async def stats(client, market, symbol, interval):
    if market == "crypto":
        rate, samples = await hyper_stats(client, symbol)
    else:
        rate, samples = await asyncio.gather(funding(client, market, symbol),
                                              interest(client, market, symbol, interval), return_exceptions=True)
    points = {}
    for stamp, value in samples if isinstance(samples, list) else []:
        try:
            ts, oi = int(stamp), number(value)
            if 0 < ts <= time.time()*1000 + 5000 and oi >= 0:
                points[ts] = oi
        except ERRORS:
            continue
    try:
        rate = number(rate)
    except ERRORS:
        rate = None
    if not points and rate is None:
        raise ValueError("Statistics unavailable")
    return dict(market=market, symbol=symbol, interval=interval, funding=rate,
                oi=sorted(points.items()), sampledAt=int(time.time()*1000))


def mount_contract_data(app, patterns):
    @app.get("/api/public/okx-markets", include_in_schema=False)
    async def directory():
        async with httpx.AsyncClient(timeout=5) as client:
            results = await asyncio.gather(*(okx(client, "public/instruments", instType=kind)
                                             for kind in ("SPOT", "SWAP")), return_exceptions=True)
        ids = sorted({r["instId"] for rows in results if isinstance(rows, list) for r in rows
                      if isinstance(r, dict) and r.get("state") == "live" and re.fullmatch(OKX_SYMBOL, r.get("instId", ""))})
        if not ids:
            raise HTTPException(503, "OKX unavailable")
        return JSONResponse(ids, headers={"Cache-Control": "public, max-age=300, s-maxage=1800"})

    @app.get("/api/public/contract-stats", include_in_schema=False)
    async def contract_stats(market: str, symbol: str, interval: str):
        if (market not in ("crypto", "bn", "okx") or not re.fullmatch(patterns[market], symbol)
                or interval not in OKX_PERIOD or market == "okx" and not symbol.endswith("-SWAP")):
            raise HTTPException(400, "Invalid perpetual contract")
        try:
            async with httpx.AsyncClient(timeout=5) as client:
                result = await stats(client, market, symbol, interval)
        except ERRORS:
            raise HTTPException(503, "Statistics unavailable")
        return JSONResponse(result, headers={"Cache-Control": "public, max-age=0, s-maxage=15"})
