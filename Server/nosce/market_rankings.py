"""Public ranking data for the market list. Values belong to instrument IDs."""
import asyncio
from collections import Counter
import math
import re
import time

import httpx
from fastapi import HTTPException
from fastapi.responses import JSONResponse

from .binance_feed import contract_category
from .contract_data import okx, OKX_SYMBOL

HL = "https://api.hyperliquid.xyz/info"
BINANCE = "https://fapi.binance.com/fapi/v1"
COINLORE = "https://api.coinlore.net/api"
FRESH_SECONDS = 300
MAX_AGE_SECONDS = 1800
# Resolve frequently traded symbols with known collisions by CoinLore's asset identity.
COIN_IDENTITIES = {
    "BTC": "bitcoin", "ETH": "ethereum", "SOL": "solana", "HYPE": "hyperliquid",
    "BNB": "binance-coin", "XRP": "ripple", "DOGE": "dogecoin", "ADA": "cardano",
    "AVAX": "avalanche", "LINK": "chainlink", "TRX": "tron", "DOT": "polkadot",
    "USDC": "usd-coin", "USDT": "tether", "SHIB": "shiba-inu", "PEPE": "pepe",
}


def numeric_value(raw, *, allow_zero=False):
    if isinstance(raw, bool):
        return None
    try:
        value = float(raw)
        return value if math.isfinite(value) and (value > 0 or (allow_zero and value == 0)) else None
    except (TypeError, ValueError, OverflowError):
        return None


def canonical_caps(directory, tickers):
    counts = Counter(row["symbol"].upper() for row in directory if isinstance(row.get("symbol"), str))
    values = {}
    for row in tickers:
        symbol = str(row.get("symbol", "")).upper()
        cap = numeric_value(row.get("market_cap_usd"))
        identity = COIN_IDENTITIES.get(symbol)
        if cap is not None and (row.get("nameid") == identity if identity else counts[symbol] == 1):
            values[symbol] = cap
    return values


async def json_response(client, method, url, **options):
    response = await client.request(method, url, **options)
    response.raise_for_status()
    return response.json()


async def coinlore_caps(client):
    directory = await json_response(client, "GET", f"{COINLORE}/assets/")
    tickers = []
    for start in range(0, 500, 100):
        await asyncio.sleep(1)
        page = await json_response(client, "GET", f"{COINLORE}/tickers/", params={"start": start, "limit": 100})
        tickers.extend(page["data"])
    return canonical_caps(directory["data"], tickers)


async def hyperliquid_rows(client):
    try:
        dexes = await json_response(client, "POST", HL, json={"type": "perpDexs"})
        names = sorted({entry["name"] for entry in dexes if entry and entry.get("name")})
    except (httpx.HTTPError, KeyError, TypeError, ValueError):
        names = []
    lock = asyncio.Semaphore(4)

    async def venue(name):
        async with lock:
            meta, contexts = await json_response(client, "POST", HL, json={"type": "metaAndAssetCtxs", "dex": name})
        assets = meta["universe"]
        if len(assets) != len(contexts):
            raise ValueError("Hyperliquid context count mismatch")
        rows = {}
        for asset, context in zip(assets, contexts):
            symbol = asset.get("name")
            if not symbol or asset.get("isDelisted"):
                continue
            if name and ":" not in symbol:
                symbol = name + ":" + symbol
            rows["hl:" + symbol] = (None if name else symbol, numeric_value(context.get("dayNtlVlm"), allow_zero=True))
        return rows

    rows = {}
    for group in await asyncio.gather(*(venue(name) for name in [""] + names), return_exceptions=True):
        if isinstance(group, dict):
            rows.update(group)
    return rows


async def binance_rows(client):
    meta, tickers = await asyncio.gather(
        json_response(client, "GET", f"{BINANCE}/exchangeInfo"),
        json_response(client, "GET", f"{BINANCE}/ticker/24hr"),
    )
    volumes = {row["symbol"]: numeric_value(row.get("quoteVolume"), allow_zero=True) for row in tickers}
    rows = {}
    for asset in meta["symbols"]:
        kind = contract_category(asset)
        if kind is None:
            continue
        symbol = asset["symbol"]
        rows["bn:" + symbol] = (asset["baseAsset"] if kind == "COIN" else None, volumes.get(symbol))
    return rows


async def okx_rows(client):
    rows = {}
    for batch in await asyncio.gather(*(okx(client, "market/tickers", instType=kind)
                                        for kind in ("SPOT", "SWAP")), return_exceptions=True):
        if not isinstance(batch, list):
            continue
        for ticker in batch:
            if not isinstance(ticker, dict):
                continue
            name = ticker.get("instId") or ""
            if not re.fullmatch(OKX_SYMBOL, name):
                continue
            volume = numeric_value(ticker.get("volCcy24h"), allow_zero=True)
            if name.endswith("-SWAP"):
                # Swap turnover is reported in base coins; prefer the exchange's quote amount.
                volume = numeric_value(ticker.get("volCcyQuote24h"), allow_zero=True)
            rows["okx:" + name] = (name.split("-")[0], volume)
    return rows


class MarketRankings:
    def __init__(self):
        self.lock = asyncio.Lock()
        self.sources = {}
        self.checked_at = 0

    async def snapshot(self):
        async with self.lock:
            if time.monotonic() - self.checked_at >= FRESH_SECONDS or not self.checked_at:
                async with httpx.AsyncClient(timeout=6) as client:
                    collectors = {
                        "coinlore": coinlore_caps(client),
                        "hyperliquid": hyperliquid_rows(client),
                        "binance": binance_rows(client),
                        "okx": okx_rows(client),
                    }
                    results = await asyncio.gather(*collectors.values(), return_exceptions=True)
                self.checked_at = time.monotonic()
                for source, result in zip(collectors, results):
                    if isinstance(result, dict) and result:
                        self.sources[source] = (time.time(), result)
            cutoff = time.time() - MAX_AGE_SECONDS
            active = {key: (stamp, rows) for key, (stamp, rows) in self.sources.items() if stamp >= cutoff}
            if not active:
                raise HTTPException(503, "Market rankings temporarily unavailable", headers={"Retry-After": "60"})
            _, caps = active.get("coinlore", (0, {}))
            market_cap, turnover = {}, {}
            for source in ("hyperliquid", "binance", "okx"):
                _, rows = active.get(source, (0, {}))
                for key, (symbol, volume) in rows.items():
                    cap = caps.get(symbol)
                    if cap is not None:
                        market_cap[key] = cap
                    if volume is not None:
                        turnover[key] = volume
            if not market_cap and not turnover:
                raise HTTPException(503, "Market rankings temporarily unavailable", headers={"Retry-After": "60"})
            return {"updatedAt": int(max(stamp for stamp, _ in active.values())), "marketCap": market_cap, "turnover": turnover}


def mount_market_rankings(app):
    rankings = MarketRankings()

    @app.get("/api/public/market-rankings")
    async def market_rankings():
        return JSONResponse(await rankings.snapshot(), headers={
            "Vercel-CDN-Cache-Control": "public, s-maxage=300, stale-while-revalidate=300",
        })
