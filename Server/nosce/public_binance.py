"""Bounded Binance USD-M snapshots for Island clients with intermittent connectivity."""
import math
import re
import time

import httpx
from fastapi import HTTPException
from fastapi.responses import JSONResponse

from .binance_feed import BASE, contract_category


def mark(row, symbol, now):
    try:
        name, raw, stamp = row["symbol"], row["markPrice"], int(row["time"])
        price = float(raw)
        if ((symbol is None or name == symbol) and name.endswith("USDT")
                and math.isfinite(price) and price > 0 and -5000 <= now - stamp < 90000):
            return {"symbol": name, "markPrice": str(raw), "time": stamp}
    except (ValueError, KeyError, TypeError, AttributeError, OverflowError):
        pass
    return None


def mount_binance(app):
    @app.get("/api/public/binance", include_in_schema=False)
    async def snapshot(feed: str, symbol: str | None = None, interval: str | None = None,
                       startTime: int | None = None, endTime: int | None = None, limit: int | None = None):
        invalid = HTTPException(400, "Invalid Binance snapshot")
        if symbol is not None and not re.fullmatch(r"[\w.-]{1,80}USDT", symbol):
            raise invalid
        params = {"symbol": symbol} if symbol else {}
        if feed in ("premiumIndex", "exchangeInfo"):
            if (feed == "exchangeInfo" and symbol) or any(x is not None for x in (interval, startTime, endTime, limit)):
                raise invalid
            ttl = 300 if feed == "exchangeInfo" else 2
        elif feed in ("klines", "markPriceKlines"):
            if not symbol or startTime is None or endTime is None or not 0 <= startTime <= endTime < 10**14:
                raise invalid
            if feed == "markPriceKlines":
                if interval != "1m" or limit != 1 or endTime - startTime != 59999:
                    raise invalid
                ttl = 120
            else:
                if interval not in ("15m", "1h", "4h", "1d", "1w") or limit is not None:
                    raise invalid
                ttl = 2
            params.update(interval=interval, startTime=startTime, endTime=endTime, limit=limit or 500)
        else:
            raise invalid
        try:
            async with httpx.AsyncClient(timeout=5) as client:
                response = await client.get(BASE + "/fapi/v1/" + feed, params=params)
                data = response.raise_for_status().json()
            if feed == "exchangeInfo":
                fields = ("symbol", "baseAsset", "status", "contractType", "quoteAsset", "underlyingType", "marginAsset")
                rows = [{k: r[k] for k in fields if k in r} for r in data["symbols"]
                        if isinstance(r, dict) and contract_category(r) and r.get("symbol") and r.get("baseAsset")]
                if not rows:
                    raise ValueError
                data = {"symbols": rows}
            elif feed == "premiumIndex":
                now = int(time.time() * 1000)
                data = mark(data, symbol, now) if symbol else [m for r in data if (m := mark(r, None, now))]
                if not data:
                    raise ValueError
            elif not isinstance(data, list) or any(not isinstance(r, list) or len(r) < 7 for r in data):
                raise ValueError
            return JSONResponse(data, headers={"Cache-Control": f"public, max-age=0, s-maxage={ttl}"})
        except (httpx.HTTPError, TypeError, ValueError, KeyError, AttributeError, OverflowError):
            raise HTTPException(503, "Binance snapshot unavailable")
