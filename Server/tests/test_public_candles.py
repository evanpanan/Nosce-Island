from datetime import datetime
from zoneinfo import ZoneInfo

from fastapi import FastAPI
from fastapi.testclient import TestClient

from nosce import public_candles as charts
from nosce.website_languages import LANGUAGES, render_chart, render_home


def test_stock_buckets_and_lunch():
    zone = ZoneInfo("Asia/Hong_Kong")
    def at(h, m):
        return datetime(2025, 8, 8, h, m, tzinfo=zone)
    rows = {at(9, 30): [5, 6, 4, 5, 100], at(11, 30): [5, 7, 3, 7, 120],
            at(12, 0): [9, 99, 4, 9, 400], at(13, 0): [7, 8, 5, 6, 80],
            at(14, 30): [6, 7, 6, 7, 55], at(15, 30): [7, 8, 9, 10, 12]}
    result = charts.sessions(rows, "4h", True, at(16, 0).timestamp())
    assert result == [[at(9, 30).timestamp()*1000, 5, 8, 3, 6, 300],
                      [at(14, 30).timestamp()*1000, 6, 7, 6, 7, 55]]


def test_week_distinguishes_year_and_uses_local_exchange_time():
    zone = ZoneInfo("America/New_York")
    rows = {datetime(2025, 12, 31, 9, 30, tzinfo=zone): [5, 6, 4, 5, 100],
            datetime(2026, 1, 2, 9, 30, tzinfo=zone): [5, 7, 4, 7, 50],
            datetime(2026, 1, 5, 9, 30, tzinfo=zone): [7, 8, 5, 6, 80]}
    result = charts.sessions(rows, "1w", False, 2_000_000_000)
    assert [b[1:] for b in result] == [[5, 7, 4, 7, 150], [7, 8, 5, 6, 80]]


def test_chart_routes_and_fallback(monkeypatch):
    app = FastAPI()
    charts.mount_candles(app)
    calls = []

    async def empty(*args):
        calls.append("empty")
        raise ValueError()

    async def alternate(client, symbol, interval, hk, zone):
        assert symbol == "AAPL" and interval == "1d" and not hk
        return "Tencent Finance", [[100, 1, 2, 1, 2, 10], [200, 2, 3, 1, 1, 20]]

    monkeypatch.setattr(charts, "yahoo", empty)
    monkeypatch.setattr(charts, "alternate", alternate)
    with TestClient(app) as client:
        path = "/api/public/candles?market=us&interval=1d&symbol="
        assert client.get(path + "../invalid").status_code == 400
        assert client.get(path.replace("1d", "1m") + "AAPL").status_code == 400
        assert not calls
        response = client.get(path + "AAPL")
        assert response.json()["source"] == "Tencent Finance"
        assert "s-maxage=30" in response.headers["cache-control"]
        monkeypatch.setattr(charts, "alternate", empty)
        assert client.get(path + "AAPL").status_code == 503


def test_chart_locales():
    for code in LANGUAGES:
        assert render_home(code).count(f'href="/{code}/chart/"') == 2
        page = render_chart(code)
        assert '<canvas' in page and f'href="/{code}/"' in page
        assert 'chart.js' in page and 'chart.css' in page
        assert ('美股' in page) == (code == "zh")


def test_binance_contract_does_not_fall_back_to_another_exchange(monkeypatch):
    app = FastAPI()
    charts.mount_candles(app)

    async def contract(client, symbol, interval):
        assert symbol == "ETHUSDT" and interval == "4h"
        return "Binance Futures", [[100, 1, 2, 1, 2, 10], [200, 2, 3, 1, 1, 20]]

    monkeypatch.setattr(charts, "binance", contract)
    with TestClient(app) as client:
        path = "/api/public/candles?market=bn&interval=4h&symbol="
        assert client.get(path + "ETH").status_code == 400
        result = client.get(path + "ETHUSDT").json()
        assert result["source"] == "Binance Futures"
        assert result["market"] == "bn"
