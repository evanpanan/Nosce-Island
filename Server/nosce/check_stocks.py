"""Check personal Longbridge access in memory without an Island account or production DB."""
import argparse
import asyncio
import getpass
import os
import secrets
import sys
from contextlib import closing

import httpx

from .config import Settings
from .database import Store
from .longbridge import LongbridgeFeed, symbols


async def check(client, prompt=False):
    def credential(name):
        value = os.getenv(name, "").strip()
        if not value and prompt and sys.stdin.isatty():
            value = getpass.getpass(name + ": ").strip()
        return value

    settings = Settings(database=":memory:", token_key=secrets.token_hex(32),
                        stock_provider="longbridge", stock_test_user="local-only",
                        longbridge_key=credential("LONGBRIDGE_APP_KEY"),
                        longbridge_secret=credential("LONGBRIDGE_APP_SECRET"),
                        longbridge_token=credential("LONGBRIDGE_ACCESS_TOKEN"),
                        longbridge_symbols=os.getenv("LONGBRIDGE_SYMBOLS", "700.HK,AAPL.US"))
    if not settings.private_stock_user:
        print("缺少长桥 App Key、App Secret 或 Access Token。可在本机终端使用 --prompt 输入。", file=sys.stderr)
        return 2
    try:
        requested = symbols(settings.longbridge_symbols)
    except ValueError as error:
        print(error, file=sys.stderr)
        return 2
    if len(requested) > 16:
        print("单次验价最多 16 只，请缩短 LONGBRIDGE_SYMBOLS。", file=sys.stderr)
        return 2
    with closing(Store(settings.database, settings.token_key)) as store:
        feed = LongbridgeFeed(settings, store, client)
        catalog = await feed.catalog()
        ids = list(catalog)
        quotes = []
        for start in range(0, len(ids), 8):
            quotes.extend(await feed.quotes(ids[start:start + 8]))
        for quote in quotes:
            print(quote.id, quote.price, quote.currency, quote.wire()["updatedAt"], quote.source)
        missing = set(requested) - {catalog[q.id].provider_symbol for q in quotes}
        if missing:
            print("未取得报价，请检查凭证、网络、代码和行情权限。", ", ".join(sorted(missing)), file=sys.stderr)
            return 1
    return 0


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prompt", action="store_true", help="Prompt for missing credentials without echoing them")
    args = parser.parse_args()
    async with httpx.AsyncClient() as client:
        return await check(client, args.prompt)


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
