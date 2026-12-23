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


def test_batched_chart_quotes_validate_market_and_reference_prices(monkeypatch):
    import httpx
    from nosce import public_chart_quotes as feed

    app = FastAPI()
    charts.mount_candles(app)
    calls = []

    def upstream(request):
        calls.append(request.url.host)
        if request.url.host == 'api.hyperliquid.xyz':
            return httpx.Response(200, json=[
                {'universe': [{'name': 'ETH'}, {'name': 'BTC'}, {'name': 'SOL'}]},
                [{'markPx': '101', 'prevDayPx': '100'}, {'markPx': 'nan', 'prevDayPx': '20'},
                 {'markPx': '30', 'prevDayPx': '0'}]])
        if request.url.host == 'fapi.binance.com':
            return httpx.Response(200, json={'symbol': 'ETHUSDT', 'lastPrice': '99', 'openPrice': '100'})
        assert request.url.host == 'qt.gtimg.cn'
        return httpx.Response(200, content=b'v_hk00700="100~a~00700~35.2~36";\nv_usAAPL="200~a~AAPL.OQ~200~190";')

    factory = httpx.AsyncClient
    monkeypatch.setattr(feed.httpx, 'AsyncClient', lambda **kw: factory(transport=httpx.MockTransport(upstream), **kw))
    with TestClient(app) as client:
        path = '/api/public/chart-quotes?market='
        for query in ['us&symbols=../bad', 'crypto&symbols=BTC,xyz:ETH', 'hk&symbols=0',
                      'bn&symbols=ETH', 'us&symbols=' + ','.join(['AAPL'] * 33)]:
            assert client.get(path + query).status_code == 400
        assert not calls
        result = client.get(path + 'crypto&symbols=ETH,BTC,SOL')
        assert result.json() == {'ETH': {'price': 101, 'previous': 100}}
        assert 's-maxage=5' in result.headers['cache-control']
        assert client.get(path + 'bn&symbols=ETHUSDT').json() == {'ETHUSDT': {'price': 99, 'previous': 100}}
        assert client.get(path + 'us&symbols=AAPL').json() == {'AAPL': {'price': 200, 'previous': 190}}
        assert client.get(path + 'hk&symbols=00700').json() == {'00700': {'price': 35.2, 'previous': 36}}
        assert len(calls) == 4


def test_missing_yahoo_daily_close_uses_only_same_session_quote():
    import asyncio
    import httpx

    zone = ZoneInfo('Asia/Hong_Kong')
    day = datetime(2025, 1, 6, 9, 30, tzinfo=zone).timestamp()
    meta = dict(symbol='0700.HK', currency='HKD', exchangeTimezoneName=zone.key, instrumentType='EQUITY',
                regularMarketTime=day + 86400 + 6*3600, regularMarketPrice=345.4)
    quote = dict(open=[350, 345], high=[355, 347], low=[349, 343], close=[351.2, None], volume=[100, 120])
    data = dict(meta=meta, timestamp=[day, day + 86400], indicators={'quote': [quote]})

    def upstream(request):
        return httpx.Response(200, json={'chart': {'result': [data]}})

    async def load(interval):
        async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
            return (await charts.yahoo(client, '00700', interval, True, zone))[1]

    assert [bar[4] for bar in asyncio.run(load('1d'))] == [351.2, 345.4]
    assert asyncio.run(load('1w'))[-1][4] == 345.4
    meta['regularMarketTime'] += 86400
    assert [bar[4] for bar in asyncio.run(load('1d'))] == [351.2]


def test_older_contract_pages_are_exclusive_and_allow_singleton_and_end(monkeypatch):
    import json
    import httpx

    app = FastAPI()
    charts.mount_candles(app)
    before = 1_700_000_000_000
    step = 4 * 3600_000
    requests = []

    def upstream(request):
        requests.append(request)
        if request.method == "POST":
            req = json.loads(request.content)["req"]
            assert req == dict(coin="BTC", interval="4h", startTime=before - 512 * step, endTime=before - 1)
            return httpx.Response(200, json=[
                dict(s="BTC", i="4h", t=t, o=2, h=3, l=1, c=2, v=0)
                for t in [before, before-step, before-step, before-2*step]])
        params = request.url.params
        assert params["symbol"] == "BTCUSDT" and params["limit"] == "512"
        end = int(params["endTime"])
        assert end in (before-1, before-step-1)
        rows = [[before-step, 2, 3, 1, 2, 0]] if end == before-1 else []
        return httpx.Response(200, json=rows)

    factory = httpx.AsyncClient
    monkeypatch.setattr(charts.httpx, "AsyncClient", lambda **kw: factory(transport=httpx.MockTransport(upstream), **kw))
    with TestClient(app) as client:
        path = "/api/public/candles?interval=4h&market="
        for value in (0, -1, 10**15):
            assert client.get(f"{path}crypto&symbol=BTC&before={value}").status_code == 400
        assert not requests
        page = client.get(f"{path}crypto&symbol=BTC&before={before}")
        assert [r[0] for r in page.json()["bars"]] == [before-2*step, before-step]
        assert "s-maxage=300" in page.headers["cache-control"]
        url = f"{path}bn&symbol=BTCUSDT&before="
        assert client.get(url+str(before)).json()["bars"] == [[before-step, 2, 3, 1, 2, 0]]
        assert client.get(url+str(before-step)).json()["bars"] == []


def test_older_stock_page_stays_on_provider_and_excludes_boundary(monkeypatch):
    import httpx

    app = FastAPI()
    charts.mount_candles(app)
    zone = ZoneInfo("America/New_York")
    start = datetime(2025, 5, 6, 9, 30, tzinfo=zone)
    t = int(start.timestamp())
    monkeypatch.setattr(charts.time, "time", lambda: t + 86400)

    def upstream(request):
        assert request.url.host == "query1.finance.yahoo.com"
        assert request.url.params["interval"] == "60m"
        assert request.url.params["period2"] == str(t+14400)
        assert "range" not in request.url.params
        meta = dict(symbol="AAPL", currency="USD", exchangeTimezoneName=zone.key, instrumentType="EQUITY")
        quote = dict(open=[1, 2, 4], high=[2, 4, 5], low=[1, 2, 4], close=[2, 4, 5], volume=[12, 14, 16])
        row = dict(meta=meta, timestamp=[t, t+3600, t+14400], indicators={"quote": [quote]})
        return httpx.Response(200, json={"chart": {"result": [row]}})

    factory = httpx.AsyncClient
    monkeypatch.setattr(charts.httpx, "AsyncClient", lambda **kw: factory(transport=httpx.MockTransport(upstream), **kw))
    with TestClient(app) as client:
        url = f"/api/public/candles?market=us&symbol=AAPL&interval=4h&before={(t+14400)*1000}"
        assert client.get(url+"&source=Hyperliquid").status_code == 400
        assert client.get(url+"&source=Yahoo+Finance").json()["bars"] == [[t*1000, 1, 4, 1, 4, 26]]
