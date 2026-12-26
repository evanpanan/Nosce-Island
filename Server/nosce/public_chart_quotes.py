"""Batched reference prices for the public chart, scoped to one venue."""
from math import isfinite
import re

import httpx
from .contract_data import okx_quotes
from fastapi import HTTPException
from fastapi.responses import JSONResponse


def quotes(rows, symbols):
    result = {}
    for name, price, previous in rows:
        if name not in symbols:
            continue
        try:
            price, previous = float(price), float(previous)
        except (ValueError, TypeError, OverflowError):
            continue
        if isfinite(price) and isfinite(previous) and min(price, previous) > 0:
            result[name] = {"price": price, "previous": previous}
    return result


async def load_quotes(client, market, symbols, dex):
    if market == "okx":
        return await okx_quotes(client, symbols)
    if market == "crypto":
        response = await client.post("https://api.hyperliquid.xyz/info",
                                     json={"type": "metaAndAssetCtxs", "dex": dex})
        meta, contexts = response.raise_for_status().json()
        assets = meta["universe"]
        if len(assets) != len(contexts):
            raise ValueError("Inconsistent context count")
        rows = []
        for asset, context in zip(assets, contexts):
            if asset.get("isDelisted") or not context:
                continue
            name = asset["name"]
            if dex and ":" not in name:
                name = dex + ":" + name
            rows.append((name, context.get("markPx"), context.get("prevDayPx")))
        return quotes(rows, symbols)
    if market == "bn":
        params = {"symbol": symbols[0]} if len(symbols) == 1 else {}
        response = await client.get("https://fapi.binance.com/fapi/v1/ticker/24hr", params=params)
        data = response.raise_for_status().json()
        if isinstance(data, dict):
            data = [data]
        return quotes(((item.get("symbol"), item.get("lastPrice"), item.get("openPrice"))
                       for item in data), symbols)

    keys = {("hk" + symbol.zfill(5) if market == "hk" else "us" + symbol.replace("-", ".")): symbol
            for symbol in symbols}
    response = await client.get("https://qt.gtimg.cn/q=" + ",".join(keys))
    rows = []
    for line in response.raise_for_status().content.decode("gb18030", errors="replace").split(";"):
        key, _, raw = line.strip().partition("=")
        symbol = keys.get(key.removeprefix("v_"))
        fields = raw.strip('"').split("~")
        if symbol and len(fields) >= 5:
            rows.append((symbol, fields[3], fields[4]))
    return quotes(rows, symbols)


def mount_chart_quotes(app, patterns):
    @app.get("/api/public/chart-quotes", include_in_schema=False)
    async def chart_quotes(market: str, symbols: str):
        names = symbols.split(",")
        if (market not in patterns or len(names) > 32 or len(symbols) > 1024
                or any(not re.fullmatch(patterns[market], name) or market == "hk" and not int(name)
                       for name in names)):
            raise HTTPException(400, "Invalid instruments")
        venues = {name.rpartition(":")[0] for name in names}
        if len(venues) != 1:
            raise HTTPException(400, "Mixed venues")
        try:
            async with httpx.AsyncClient(timeout=5, headers={"User-Agent": "NosceIsland/1.0"}) as client:
                result = await load_quotes(client, market, names, venues.pop())
        except (httpx.HTTPError, ValueError, TypeError, KeyError, AttributeError, IndexError):
            raise HTTPException(503, "Quotes unavailable")
        ttl = 2 if market == "okx" else 5 if market in ("crypto", "bn") else 30
        return JSONResponse(result, headers={"Cache-Control": f"public, max-age=0, s-maxage={ttl}"})
