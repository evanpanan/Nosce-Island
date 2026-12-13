"""Owner-only Longbridge snapshots. Only two read-only market-data routes are used."""
import hashlib
import hmac
import json
import logging
import re

import httpx

from .models import Instrument, Quote, finite, now

log = logging.getLogger("nosce.longbridge")


def symbols(raw):
    result = []
    for value in raw.split(","):
        value = value.strip().upper()
        if re.fullmatch(r"[0-9]{1,5}\.HK", value) and int(value[:-3]):
            value = f"{int(value[:-3])}.HK"
        elif not re.fullmatch(r"[A-Z][A-Z0-9.-]{0,15}\.US", value):
            raise ValueError("Invalid LONGBRIDGE_SYMBOLS entry")
        if value not in result:
            result.append(value)
    if len(result) > 500:
        raise ValueError("At most 500 private test symbols per static-info request")
    return result


def headers(cfg, path, body, timestamp):
    # The API signature includes the final newline of the signed headers.
    signed = "authorization;x-api-key;x-timestamp"
    canonical = (f"POST|{path}||authorization:{cfg.longbridge_token}\n"
                 f"x-api-key:{cfg.longbridge_key}\nx-timestamp:{timestamp}\n"
                 f"|{signed}|{hashlib.sha1(body).hexdigest()}")
    message = "HMAC-SHA256|" + hashlib.sha1(canonical.encode()).hexdigest()
    signature = hmac.new(cfg.longbridge_secret.encode(), message.encode(), "sha256").hexdigest()
    return {"Authorization": cfg.longbridge_token, "X-Api-Key": cfg.longbridge_key,
            "X-Timestamp": str(timestamp), "Content-Type": "application/json",
            "X-Api-Signature": f"HMAC-SHA256 SignedHeaders={signed}, Signature={signature}"}


def instrument(row):
    raw = row["symbol"]
    hk = raw.endswith(".HK")
    market = "HK" if hk else "US"
    currency = "HKD" if hk else "USD"
    exchange = {"SEHK": "HKEX", "NASD": "NASDAQ", "NYSE": "NYSE"}.get(row.get("exchange"))
    if (not exchange or hk != (exchange == "HKEX") or row.get("currency") != currency
            or row.get("board") != ("HKEquity" if hk else "USMain")):
        raise ValueError("Unexpected listing")
    ticker = raw[:-3].zfill(4) if hk else raw[:-3]
    return Instrument(id=f"stock:{exchange}:{ticker}", symbol=ticker,
                      name=row.get("name_cn") or row.get("name_en") or ticker,
                      market=market, region=market, exchange=exchange, currency=currency,
                      provider="longbridge", provider_symbol=raw)


def snapshot(item, raw, received):
    stamp = finite(raw["timestamp"])
    if raw["symbol"] != item.provider_symbol or not 0 < stamp <= received + 5:
        raise ValueError("Wrong instrument or trade time")
    price = finite(raw["last_done"])
    prev = finite(raw.get("prev_close") or 0)
    # trade_status describes the security, not whether the venue is currently open.
    return Quote(id=item.id, symbol=item.symbol, currency=item.currency, price=price,
                 change=(price / prev - 1) * 100 if prev > 0 else None,
                 updated_at=stamp, received_at=received, source="Longbridge · " + item.exchange,
                 basis="last", delay_seconds=0, market_state="unknown")


class LongbridgeFeed:
    def __init__(self, settings, store, client):
        self.cfg, self.store, self.client = settings, store, client
        self.symbols = symbols(settings.longbridge_symbols)
        scope = json.dumps([settings.stock_test_user, settings.longbridge_key,
                            settings.longbridge_secret, settings.longbridge_token, self.symbols])
        self.prefix = "longbridge:" + store.digest(scope) + ":"

    def exchanges(self):
        result = []
        if any(key.endswith(".US") for key in self.symbols):
            result.extend([(name, "US", "USD", 0) for name in ("NASDAQ", "NYSE")])
        if any(key.endswith(".HK") for key in self.symbols):
            result.append(("HKEX", "HK", "HKD", 0))
        return result

    async def fetch(self, route, tickers):
        if self.cfg.active_stock_provider != "longbridge" or route not in {"quotes", "static-info"}:
            raise ValueError("Private feed disabled")
        if not self.store.limit("longbridge:upstream", self.cfg.stock_requests_per_minute):
            raise ValueError("Quote request budget reached")
        path = "/v1/quote/" + route
        body = json.dumps({"symbol": tickers}, separators=(",", ":")).encode()
        response = await self.client.post("https://openapi.longbridge.com" + path, content=body,
            headers=headers(self.cfg, path, body, int(now())), timeout=8, follow_redirects=False)
        response.raise_for_status()
        data = response.json()
        if not isinstance(data, dict) or data.get("code") != 0:
            raise ValueError("Market data unavailable")
        rows = data["data"]["secu_quote" if route == "quotes" else "secu_static_info"]
        if not isinstance(rows, list):
            raise ValueError("Malformed market data")
        return [row for row in rows if isinstance(row, dict) and row.get("symbol") in tickers]

    async def catalog(self):
        key = self.prefix + "catalog"
        cached, stamp = self.store.get_cache(key)
        items = {row["id"]: Instrument.model_validate(row) for row in cached or []}
        if items and stamp > now() - 86400:
            return items
        try:
            fresh = {}
            for row in await self.fetch("static-info", self.symbols):
                try:
                    item = instrument(row)
                    fresh[item.id] = item
                except (KeyError, ValueError, TypeError):
                    continue
            if fresh:
                self.store.put_cache(key, [item.model_dump() for item in fresh.values()])
            return fresh
        except (httpx.HTTPError, KeyError, TypeError, ValueError):
            log.warning("Private stock directory unavailable")
            return items

    async def quotes(self, ids):
        catalog = await self.catalog()
        ids = [key for key in ids if key in catalog]
        if not ids:
            raise ValueError("Stock outside private selection")
        values, missing = {}, {}
        for key in ids:
            old, stamp = self.store.get_cache(self.prefix + key)
            if old:
                values[key] = Quote.model_validate(old)
            if not old or stamp <= now() - 15:
                missing[catalog[key].provider_symbol] = catalog[key]
        if missing:
            try:
                rows = await self.fetch("quotes", list(missing))
            except (httpx.HTTPError, KeyError, TypeError, ValueError):
                log.warning("Private snapshot unavailable; retaining original timestamps")
                rows = []
            received = now()
            for row in rows:
                item = missing[row["symbol"]]
                try:
                    value = snapshot(item, row, received)
                except (KeyError, ValueError, TypeError, OverflowError):
                    continue
                if item.id in values and values[item.id].updated_at > value.updated_at:
                    continue
                values[item.id] = value
                self.store.put_cache(self.prefix + item.id, value.model_dump())
        return [values[key] for key in ids if key in values]
