"""Read-only OHLCV for the public chart. No user, account or database dependency."""
from datetime import datetime, timedelta
from math import isfinite
import re
import time
from zoneinfo import ZoneInfo

import httpx
from fastapi import HTTPException
from fastapi.responses import JSONResponse

from .public_binance import mount_binance
from .contract_data import OKX_PERIOD, OKX_SYMBOL, mount_contract_data, okx
from .public_chart_quotes import mount_chart_quotes

MINUTES = {"15m": 15, "1h": 60, "4h": 240, "1d": 1440, "1w": 10080}
PATTERNS = {"okx": OKX_SYMBOL, "crypto": r"[\w.:-]{1,96}", "bn": r"[\w.-]{1,80}USDT", "us": r"[A-Z][A-Z0-9.-]{0,15}", "hk": r"[0-9]{1,5}"}
INVALID = (ValueError, KeyError, TypeError, IndexError, OverflowError, OSError, AttributeError)


def candle(stamp, values):
    o, h, low, c, v = map(float, values)
    if not all(map(isfinite, (o, h, low, c, v))) or v < 0 or not 0 < low <= min(o, c) <= max(o, c) <= h:
        raise ValueError("Invalid candle")
    return [int(stamp), o, h, low, c, v]


def sessions(rows, interval, hk, now, before=None):
    """Bucket regular-session trades in exchange time, never across days or HK lunch."""
    grouped = {}
    for stamp, values in sorted(rows.items()):
        if stamp.timestamp() > now or stamp.weekday() > 4:
            continue
        try:
            bar = candle(0, values)
        except INVALID:
            continue
        start = stamp.replace(hour=9, minute=30, second=0, microsecond=0)
        if interval == "1w":
            start -= timedelta(days=start.weekday())
        elif interval != "1d":
            elapsed = (stamp.hour * 60 + stamp.minute) - 570
            if not 0 <= elapsed < 390 or (hk and 150 <= elapsed < 210):
                continue
            if hk and elapsed >= 210:
                if interval == "4h":
                    elapsed -= 60
                else:
                    start += timedelta(minutes=210)
                    elapsed -= 210
            offset = elapsed // MINUTES[interval] * MINUTES[interval]
            if hk and interval == "4h" and offset >= 150:
                offset += 60
            start += timedelta(minutes=offset)
        key = int(start.timestamp()) * 1000
        if before is not None and key >= before:
            continue
        if key in grouped:
            first = grouped[key]
            first[2] = max(first[2], bar[2])
            first[3] = min(first[3], bar[3])
            first[4] = bar[4]
            first[5] += bar[5]
        else:
            bar[0] = key
            grouped[key] = bar
    return list(grouped.values())[-512:]


async def yahoo(client, symbol, interval, hk, zone, before=None):
    ticker = f"{int(symbol):04d}.HK" if hk else symbol.replace(".", "-")
    period, span = {"15m": ("15m", "1mo"), "1h": ("30m" if hk else "60m", "1mo" if hk else "3mo"),
                    "4h": ("60m", "2y"),
                    "1d": ("1d", "2y"), "1w": ("1d", "5y")}[interval]
    params = {"interval": period, "includePrePost": "false"}
    if before is None:
        params["range"] = span
    else:
        # Start at a session boundary so the first group is never a partial candle.
        end = datetime.fromtimestamp(before / 1000, zone)
        days = {"15m": 42, "1h": 140, "4h": 410, "1d": 840, "1w": 3800}[interval]
        start = (end - timedelta(days=days)).replace(hour=0, minute=0)
        if interval == "1w":
            start -= timedelta(days=start.weekday())
        if period != "1d":
            # Yahoo limits 15/30 minute and hourly retention independently.
            retention = 730 if period == "60m" else 60
            cutoff = datetime.fromtimestamp(time.time(), zone) - timedelta(days=retention - 1)
            start = max(start, cutoff.replace(hour=0, minute=0, second=0, microsecond=0))
        if start >= end:
            return "Yahoo Finance", []
        params.update(period1=int(start.timestamp()), period2=before // 1000)
    result = await client.get("https://query1.finance.yahoo.com/v8/finance/chart/" + ticker, params=params)
    row = result.raise_for_status().json()["chart"]["result"][0]
    meta = row["meta"]
    if (meta["symbol"] != ticker or meta["currency"] != ("HKD" if hk else "USD")
            or meta["exchangeTimezoneName"] != zone.key or meta.get("instrumentType") not in ("EQUITY", "ETF")):
        raise ValueError("Unexpected instrument")
    if before is not None and not row.get("timestamp"):
        return "Yahoo Finance", []
    series = row["indicators"]["quote"][0]
    columns = [series[key] for key in ("open", "high", "low", "close", "volume")]
    rows = {datetime.fromtimestamp(t, zone): values for t, *values in zip(row["timestamp"], *columns)}
    # Yahoo can omit the final daily close while reporting the same session's regular price.
    if rows and period == "1d" and meta.get("regularMarketTime"):
        latest = max(rows)
        trade = datetime.fromtimestamp(meta["regularMarketTime"], zone)
        if trade.date() == latest.date() and rows[latest][3] is None:
            rows[latest][3] = meta.get("regularMarketPrice")
    if hk and interval == "4h":
        # Yahoo labels the 13:00–13:30 trades with the 12:30 hourly bucket.
        rows = {t.replace(hour=13, minute=0) if (t.hour, t.minute) == (12, 30) else t: v
                for t, v in rows.items()}
    return "Yahoo Finance", sessions(rows, interval, hk, time.time(), before)


async def alternate(client, symbol, interval, hk, zone, before=None):
    rows = {}
    end = datetime.fromtimestamp(before / 1000, zone) if before else None
    if interval in ("1d", "1w"):
        endpoint = "fqkline" if hk else "usfqkline"
        keys = [f"hk{int(symbol):05d}"] if hk else ["us" + symbol.replace("-", ".") + ext for ext in (".OQ", ".N")]
        until = (end.date() - timedelta(days=1)).isoformat() if end else ""
        for key in keys:
            response = await client.get(f"https://web.ifzq.gtimg.cn/appstock/app/{endpoint}/get",
                                        params={"param": f"{key},day,,{until},640,qfq"})
            data = response.raise_for_status().json().get("data")
            if not isinstance(data, dict) or key not in data:
                continue
            row = data[key]
            for d, o, c, h, low, v, *_ in row.get("qfqday") or row.get("day") or []:
                rows[datetime.fromisoformat(d).replace(tzinfo=zone)] = (o, h, low, c, v)
            if rows:
                break
        provider = "Tencent Finance"
    elif hk:
        code = f"{int(symbol):05d}"
        step = 30 if interval == "4h" else 15
        response = await client.get("https://push2his.eastmoney.com/api/qt/stock/kline/get", params={
            "secid": "116." + code, "klt": step, "fqt": 1, "lmt": 5632 if step == 30 else 1024, "end": end.strftime("%Y%m%d") if end else 20500101,
            "fields1": "f1,f2,f3,f4,f5,f6", "fields2": "f51,f52,f53,f54,f55,f56,f57"})
        data = response.raise_for_status().json()["data"]
        if data["code"] != code or data["market"] != 116:
            raise ValueError("Unexpected HK instrument")
        for record in data["klines"]:
            d, o, c, h, low, v, *_ = record.split(",")
            rows[datetime.fromisoformat(d).replace(tzinfo=zone) - timedelta(minutes=step)] = (o, h, low, c, v)
        provider = "Eastmoney"
    else:
        response = await client.get("https://stock.finance.sina.com.cn/usstock/api/json_v2.php/US_MinKService.getMinK",
                                    params={"symbol": symbol.replace("-", "."), "type": 15})
        for row in response.raise_for_status().json():
            end = datetime.fromisoformat(row["d"]).replace(tzinfo=zone)
            rows[end - timedelta(minutes=15)] = [row[k] for k in "ohlcv"]
        provider = "Sina Finance"
    return provider, sessions(rows, interval, hk, time.time(), before)


def contract_rows(response):
    rows = response.raise_for_status().json()
    if not isinstance(rows, list):
        raise ValueError("Unexpected candle response")
    return rows


async def crypto(client, symbol, interval, before=None):
    now = before - 1 if before is not None else int(time.time() * 1000)
    req = {"coin": symbol, "interval": interval, "startTime": max(0, now + 1 - 512 * MINUTES[interval] * 60000), "endTime": now}
    response = await client.post("https://api.hyperliquid.xyz/info", json={"type": "candleSnapshot", "req": req})
    bars = {}
    for item in contract_rows(response):
        try:
            if item["s"] == symbol and item["i"] == interval and 0 < item["t"] <= now:
                bars[item["t"]] = candle(item["t"], [item[k] for k in "ohlcv"])
        except INVALID:
            continue
    return "Hyperliquid", [bars[t] for t in sorted(bars)[-512:]]


async def binance(client, symbol, interval, before=None):
    params = {"symbol": symbol, "interval": interval, "limit": 512}
    if before is not None:
        params["endTime"] = before - 1
    response = await client.get("https://fapi.binance.com/fapi/v1/klines", params=params)
    bars = {}
    for row in contract_rows(response):
        try:
            if before is None or 0 < row[0] < before:
                bars[row[0]] = candle(row[0], row[1:6])
        except INVALID:
            continue
    return "Binance Futures", [bars[t] for t in sorted(bars)[-512:]]


async def okx_candles(client, symbol, interval, before=None):
    params = {"instId": symbol, "bar": OKX_PERIOD[interval], "limit": 300}
    if before:
        params["after"] = before
    rows = await okx(client, "market/history-candles" if before else "market/candles", **params)
    swap = symbol.endswith("-SWAP")
    bars = {}
    for row in rows:
        stamp = int(row[0])
        if 0 < stamp < (before or time.time() * 1000 + 5000):
            bars[stamp] = candle(stamp, [*row[1:5], row[6 if swap else 5]])
    return "OKX " + ("Swap" if swap else "Spot"), [bars[t] for t in sorted(bars)]


def mount_candles(app):
    mount_binance(app)
    mount_contract_data(app, PATTERNS)
    mount_chart_quotes(app, PATTERNS)

    @app.get("/api/public/candles", include_in_schema=False)
    async def candles(market: str, symbol: str, interval: str, before: int | None = None, source: str | None = None):
        if (market not in PATTERNS or interval not in MINUTES or not re.fullmatch(PATTERNS[market], symbol)
                or market == "hk" and int(symbol) == 0
                or before is not None and not 0 < before <= int(time.time() * 1000)):
            raise HTTPException(400, "Invalid market, symbol or interval")
        hk = market == "hk"
        async with httpx.AsyncClient(timeout=5, headers={"User-Agent": "NosceIsland/1.0"}) as client:
            contracts = {"crypto": crypto, "bn": binance, "okx": okx_candles}
            loaders = [contracts[market]] if market in contracts else [yahoo, alternate]
            if before and market not in contracts and source:
                # Never splice prices from providers with different adjustments.
                fallback = "Tencent Finance" if interval in ("1d", "1w") else "Eastmoney" if hk else "Sina Finance"
                if source not in ("Yahoo Finance", fallback):
                    raise HTTPException(400, "Invalid chart source")
                loaders = [yahoo if source == "Yahoo Finance" else alternate]
            for load in loaders:
                try:
                    args = () if market in contracts else (hk, ZoneInfo("Asia/Hong_Kong" if hk else "America/New_York"))
                    if before is not None:
                        args += (before,)
                    source, bars = await load(client, symbol, interval, *args)
                    if before is not None or len(bars) >= 2:
                        return JSONResponse(dict(market=market, symbol=symbol, interval=interval, source=source, bars=bars),
                                            headers={"Cache-Control": "public, max-age=0, s-maxage=" +
                                                     ("300" if before else "2" if market == "okx" else "5" if market in contracts else "30")})
                except (httpx.HTTPError, *INVALID):
                    continue
        raise HTTPException(503, "Chart unavailable")
