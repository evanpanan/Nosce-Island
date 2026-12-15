package com.cooper.nosceisland;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.util.List;
import com.cooper.nosceisland.MarketData.TrendPoint;
import com.cooper.nosceisland.MarketData.TrendRange;

// Run on Android with the app classes on the classpath. No network or credentials needed.
public final class EquityFeedChecks {
    private static void check(boolean value) {
        if (!value) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        JSONObject stockRows = new JSONObject("{'diff':["
                + "{'f13':116,'f12':'00700','f6':4,'f20':70},"
                + "{'f13':116,'f12':'80700','f6':8,'f20':80},"
                + "{'f13':105,'f12':'AAPL','f6':10,'f20':90},"
                + "{'f13':106,'f12':'BRK.B','f6':11,'f20':'-'}]}");
        StockRankings hkCap = new StockRankings(stockRows, true, MarketData.MarketSort.MARKET_CAP, 1);
        MarketData.Asset hkStock = new MarketData.Asset("stock:HKEX:0700");
        check(hkCap.names.size() == 1 && hkCap.names.containsKey(hkStock.id) && !hkCap.more);
        check(hkCap.metrics.value(hkStock, hkCap.sort) == 70);
        check(hkCap.metrics.label(hkStock, hkCap.sort, java.util.Locale.US).endsWith(" HKD"));
        check(new YahooEquities(hkStock.id).ticker.equals("0700.HK"));
        StockRankings usTurn = new StockRankings(stockRows, false, MarketData.MarketSort.TURNOVER, 1);
        check(usTurn.names.size() == 2 && usTurn.metrics.value(new MarketData.Asset("stock:NYSE:BRK-B"), usTurn.sort) == 11);
        check(new StockRankings(stockRows, false, MarketData.MarketSort.MARKET_CAP, 1).names.size() == 1);
        AlternateEquities us = new AlternateEquities("stock:NASDAQ:AAPL");
        JSONArray fields = new JSONArray().put(2, "AAPL.OQ").put(3, "125.5")
                .put(30, "2025-07-03 13:00:01").put(32, "-1.25").put(35, "USD");
        JSONObject row = new JSONObject().put("qt", new JSONObject()
                .put("usAAPL.OQ", fields).put("market", new JSONArray().put("time|US_close_closed")));
        MarketData.Quote quote = us.quote(row);
        check(quote.closed && quote.price == 125.5 && quote.change == -1.25);
        check(quote.tradedAt == Instant.parse("2025-07-03T17:00:01Z").toEpochMilli());
        check(!quote.supersedes(quote.receivedAt - 1, quote.tradedAt + 1, YahooEquities.SOURCE, 0));
        check(!quote.supersedes(quote.receivedAt - 1, quote.tradedAt, YahooEquities.SOURCE, 0));
        check(quote.supersedes(quote.receivedAt - 1, quote.tradedAt - 1, YahooEquities.SOURCE, 0));
        check(quote.supersedes(quote.receivedAt - 3600000, quote.tradedAt, YahooEquities.SOURCE, 0));
        check(YahooEquities.headlineQuote(quote) == quote);
        String dual = YahooEquities.sourceLabel(quote, "Sina Finance", "NASDAQ", "Quote", "Candles", " · USD");
        check(dual.equals("Quote Tencent Finance · USD\nCandles Sina Finance"));
        check(YahooEquities.sourceLabel(quote, "Eastmoney", "HKEX", "报价", "K 线", "").equals("报价 Tencent Finance\nK 线 Eastmoney"));
        String same = YahooEquities.sourceLabel(quote, quote.stockSource, "NASDAQ", "Quote", "Candles", " · USD");
        String loading = YahooEquities.sourceLabel(quote, null, "NASDAQ", "Quote", "Candles", " · USD");
        check(loading.equals("Quote Tencent Finance · USD"));
        check(same.equals(loading + "\nCandles Tencent Finance"));
        check(dual.startsWith(loading + "\n"));
        check(YahooEquities.sourceLabel(null, "Sina Finance", "NASDAQ", "Quote", "Candles", "").equals("Sina Finance"));
        check(YahooEquities.sourceLabel(null, null, "NASDAQ", "Quote", "Candles", "").equals("NASDAQ"));
        check(YahooEquities.headlineQuote(new MarketData.Quote(200, null, null, 1, 1, 0, false, YahooEquities.SOURCE)) == null);
        check(YahooEquities.headlineQuote(new MarketData.Quote(1, null, System.currentTimeMillis())) == null);
        fields.put(2, "MSFT.OQ");
        check(us.quote(row) == null);
        fields.put(2, "AAPL.OQ").put(30, "2099-01-01 10:00:00");
        check(us.quote(row) == null);

        JSONArray sessions = new JSONArray("[['2025-01-06',10,12,14,9,11],['2025-01-07',10,13,11,9,2],['2025-01-08',12,15,15,11,8]]");
        List<TrendPoint> days = us.sessions(new JSONObject().put("qfqday", sessions), "day");
        check(days.size() == 2 && days.get(0).high == 14 && days.get(1).close == 15);
        check(days.get(0).time == Instant.parse("2025-01-06T21:00:00Z").toEpochMilli());

        AlternateEquities hk = new AlternateEquities("stock:HKEX:0700");
        JSONArray minutes = new JSONArray().put("2025-01-06 11:45,10,11,12,9,50")
                .put("2025-01-06 12:00,11,13,14,11,70").put("2025-01-06 12:00,11,13,14,11,70")
                .put("2025-01-06 13:15,13,12,14,10,15");
        List<TrendPoint> hours = hk.intraday(minutes, TrendRange.HOUR, 15);
        check(hours.size() == 2 && hours.get(0).volume == 120 && hours.get(0).close == 13);
        check(hours.get(0).time == Instant.parse("2025-01-06T04:00:00Z").toEpochMilli());
        check(hours.get(1).time == Instant.parse("2025-01-06T06:00:00Z").toEpochMilli());
        check(us.sourceMinutes(TrendRange.FOUR_HOURS) == 240 && hk.sourceMinutes(TrendRange.FOUR_HOURS) == 30);
        check(us.sourceMinutes(TrendRange.QUARTER_HOUR) == 15);
        JSONArray nativeBars = new JSONArray();
        for (int i = 0; i < 300; i++) {
            java.time.LocalDate day = java.time.LocalDate.of(2023, 1, 2).plusWeeks(i / 5).plusDays(i % 5);
            for (String end : new String[]{"13:30:00", "16:00:00"}) {
                nativeBars.put(new JSONObject().put("d", day + " " + end).put("o", 10)
                        .put("h", 12).put("l", 9).put("c", 11).put("v", 30));
            }
        }
        List<TrendPoint> deep = us.intraday(nativeBars, TrendRange.FOUR_HOURS, 240);
        check(deep.size() == 600 && deep.get(0).volume == 30);
        check(deep.get(0).time == Instant.parse("2023-01-02T18:30:00Z").toEpochMilli());
        check(deep.get(1).time == Instant.parse("2023-01-02T21:00:00Z").toEpochMilli());
        JSONArray halves = new JSONArray().put("2025-01-06 12:00,11,13,14,11,70")
                .put("2025-01-06 14:30,13,12,14,10,15").put("2025-01-06 15:00,12,10,13,10,8");
        List<TrendPoint> split = hk.intraday(halves, TrendRange.FOUR_HOURS, 30);
        check(split.size() == 2 && split.get(0).volume == 85 && split.get(1).volume == 8);
        System.out.println("Equity quotes, long four-hour history, identity, timestamps, OHLC and lunch break passed");
    }
}
