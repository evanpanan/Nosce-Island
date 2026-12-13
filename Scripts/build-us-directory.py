"""Build the offline issuer index from https://www.sec.gov/files/company_tickers_exchange.json.

Run python3 Scripts/build-us-directory.py /path/to/company_tickers_exchange.json.
This file contains exchange associations only, never prices or data entitlements.
"""
import json
from pathlib import Path
import re
import sys
import zlib

source = json.loads(Path(sys.argv[1]).read_text())
venues = {"Nasdaq": "NASDAQ", "NYSE": "NYSE"}
rows = {}
for values in source["data"]:
    row = dict(zip(source["fields"], values))
    exchange = venues.get(row["exchange"])
    if not exchange:
        continue
    symbol = row["ticker"]
    name = " ".join(row["name"].split())
    if not re.fullmatch(r"[A-Z0-9.-]{1,64}", symbol) or not name:
        raise ValueError(f"Unexpected SEC entry: {symbol}")
    rows[symbol, exchange] = name
if len(rows) < 5000:
    raise ValueError("Incomplete US directory")
output = Path(__file__).resolve().parents[1] / "Shared/us_listings.deflate"
tsv = "".join(f"{symbol}\t{venue}\t{rows[symbol, venue]}\n" for symbol, venue in sorted(rows))
# Raw DEFLATE matches Foundation's NSData compression and Android's nowrap inflater.
encoder = zlib.compressobj(level=9, wbits=-15)
output.write_bytes(encoder.compress(tsv.encode("utf-8")) + encoder.flush())
print(f"{len(rows)} SEC listings")
