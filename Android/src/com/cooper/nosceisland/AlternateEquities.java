package com.cooper.nosceisland;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;

import com.cooper.nosceisland.MarketData.Quote;
import com.cooper.nosceisland.MarketData.TrendPoint;
import com.cooper.nosceisland.MarketData.TrendRange;

/** Native stock feeds for networks where Yahoo Finance is unavailable. */
final class AlternateEquities {
    static final String SOURCE = "Tencent Finance";
    // Cache each provider interval separately so a short 15-minute series cannot replace deep history.
    private static final android.util.LruCache<String, MinuteSeries> minuteCache = new android.util.LruCache<>(4);
    private static final class MinuteSeries {
        final long fetched = android.os.SystemClock.elapsedRealtime();
        final JSONArray rows;
        MinuteSeries(JSONArray rows) { this.rows = rows; }
    }
    private final boolean hk;
    private final String symbol, key;
    private final ZoneId exchange;

    AlternateEquities(String id) {
        if (!YahooEquities.supports(id)) throw new IllegalArgumentException("Invalid stock");
        hk = StockFeed.isHK(id);
        String code = id.substring(id.lastIndexOf(':') + 1);
        symbol = hk ? String.format(java.util.Locale.ROOT, "%05d", Integer.parseInt(code)) : code.replace('-', '.');
        key = hk ? "hk" + symbol : "us" + symbol + (id.startsWith("stock:NYSE:") ? ".N" : ".OQ");
        exchange = ZoneId.of(hk ? "Asia/Hong_Kong" : "America/New_York");
    }

    private JSONObject tencent(String period, int count) throws IOException, JSONException {
        String endpoint = hk ? "fqkline" : "usfqkline";
        String url = "https://web.ifzq.gtimg.cn/appstock/app/" + endpoint + "/get?param="
                + key + "," + period + ",,," + count + ",qfq";
        JSONObject response = new JSONObject(YahooEquities.download(url));
        if (response.optInt("code", -1) != 0) throw new IOException("Stock unavailable");
        return response.getJSONObject("data").getJSONObject(key);
    }

    Quote snapshot() throws IOException, JSONException {
        return quote(tencent("day", 5));
    }

    Quote quote(JSONObject row) {
        JSONObject quotes = row.optJSONObject("qt");
        if (quotes == null) return null;
        JSONArray fields = quotes.optJSONArray(key);
        if (fields == null || !key.substring(2).equals(fields.optString(2))
                || (!hk && !"USD".equals(fields.optString(35)))) return null;
        double price = fields.optDouble(3);
        if (!Double.isFinite(price) || price <= 0) return null;
        long traded;
        try {
            traded = LocalDateTime.parse(fields.optString(30).replace('/', '-').replace(' ', 'T'))
                    .atZone(exchange).toInstant().toEpochMilli();
        } catch (DateTimeException invalid) { return null; }
        long now = System.currentTimeMillis();
        if (traded <= 0 || traded > now + 5000) return null;
        double change = fields.optDouble(32);
        JSONArray market = quotes.optJSONArray("market");
        boolean closed = market != null && market.optString(0).contains(hk ? "|HK_close_" : "|US_close_");
        return new Quote(price, Double.isFinite(change) ? change : null, null, now, traded, 0, closed, SOURCE);
    }

    List<TrendPoint> history(TrendRange range, Consumer<Quote> onQuote, Consumer<String> onSource)
            throws IOException, JSONException {
        if (range == TrendRange.DAY || range == TrendRange.WEEK) {
            String period = range == TrendRange.DAY ? "day" : "week";
            JSONObject row = tencent(period, 512);
            Quote latest = quote(row);
            if (latest != null) onQuote.accept(latest);
            List<TrendPoint> points = sessions(row, period);
            onSource.accept(SOURCE);
            return points;
        }

        // A quote outage must not prevent an independent intraday chart.
        try {
            Quote latest = snapshot();
            if (latest != null) onQuote.accept(latest);
        } catch (IOException | JSONException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw unavailable;
        }
        int interval = sourceMinutes(range);
        List<TrendPoint> points;
        try {
            points = minuteHistory(range, interval);
        } catch (IOException | JSONException unavailable) {
            if (interval == 15 || Thread.currentThread().isInterrupted()) throw unavailable;
            // Keep the shorter legacy view usable when the longer feed is down.
            points = minuteHistory(range, 15);
        }
        onSource.accept(hk ? "Eastmoney" : "Sina Finance");
        return points;
    }

    int sourceMinutes(TrendRange range) {
        // US has native 4h bars. HK needs half-hour boundaries across the lunch break.
        return range != TrendRange.FOUR_HOURS ? 15 : hk ? 30 : 240;
    }

    private List<TrendPoint> minuteHistory(TrendRange range, int interval) throws IOException, JSONException {
        String cacheKey = key + ":" + interval;
        MinuteSeries saved = minuteCache.get(cacheKey);
        boolean reuse = saved != null && android.os.SystemClock.elapsedRealtime() - saved.fetched < 25_000;
        JSONArray rows = reuse ? saved.rows : fetchMinutes(interval);
        List<TrendPoint> points = intraday(rows, range, interval);
        if (!reuse) minuteCache.put(cacheKey, new MinuteSeries(rows));
        return points;
    }

    private JSONArray fetchMinutes(int interval) throws IOException, JSONException {
        if (hk) {
            String url = "https://push2his.eastmoney.com/api/qt/stock/kline/get?secid=116." + symbol
                    + "&klt=" + interval + "&fqt=1&lmt=" + (interval == 30 ? 5632 : 1024)
                    + "&end=20500101&fields1=f1,f2,f3,f4,f5,f6&fields2=f51,f52,f53,f54,f55,f56,f57";
            JSONObject data = new JSONObject(YahooEquities.download(url)).getJSONObject("data");
            if (!symbol.equals(data.optString("code")) || data.optInt("market") != 116) throw new IOException("Wrong instrument");
            return data.getJSONArray("klines");
        } else {
            String url = "https://stock.finance.sina.com.cn/usstock/api/json_v2.php/US_MinKService.getMinK?symbol="
                    + symbol + "&type=" + interval;
            return new JSONArray(YahooEquities.download(url));
        }
    }

    List<TrendPoint> sessions(JSONObject row, String period) throws JSONException {
        JSONArray rows = row.optJSONArray("qfq" + period);
        if (rows == null) rows = row.getJSONArray(period);
        TreeMap<Long, TrendPoint> bars = new TreeMap<>();
        LocalDate today = LocalDate.now(exchange);
        for (int i = 0; i < rows.length(); i++) {
            JSONArray values = rows.optJSONArray(i);
            if (values == null) continue;
            try {
                LocalDate day = LocalDate.parse(values.optString(0));
                if (day.isAfter(today)) continue;
                if ("week".equals(period)) day = day.with(DayOfWeek.FRIDAY);
                long end = day.atTime(16, hk ? 10 : 0).atZone(exchange).toInstant().toEpochMilli();
                TrendPoint bar = new TrendPoint(end, values.optDouble(1), values.optDouble(3),
                        values.optDouble(4), values.optDouble(2), values.optDouble(5));
                if (valid(bar)) bars.put(end, bar);
            } catch (DateTimeException invalid) { /* Skip malformed sessions. */ }
        }
        return checked(bars, 512);
    }

    // Both feeds timestamp the END of each bar in exchange local time.
    List<TrendPoint> intraday(JSONArray rows, TrendRange range, int interval) throws JSONException {
        TreeMap<Long, TrendPoint> bars = new TreeMap<>();
        long now = System.currentTimeMillis(), prior = 0;
        for (int i = 0; i < rows.length(); i++) {
            try {
                String[] fields = hk ? rows.getString(i).split(",") : null;
                if (hk && fields.length < 6) continue;
                JSONObject us = hk ? null : rows.getJSONObject(i);
                LocalDateTime time = LocalDateTime.parse((hk ? fields[0] : us.getString("d")).replace(' ', 'T'));
                long end = time.atZone(exchange).toInstant().toEpochMilli();
                long open = time.toLocalDate().atTime(9, 30).atZone(exchange).toInstant().toEpochMilli();
                long close = time.toLocalDate().atTime(16, 0).atZone(exchange).toInstant().toEpochMilli();
                if (end <= prior || end <= open || end > close || end - interval * 60_000L > now) continue;
                // HKEX breaks at noon. No candle should end in that gap.
                long noon = open + 150 * 60_000L, afternoon = noon + 60 * 60_000L;
                if (hk && end > noon && end <= afternoon) continue;
                if (hk && range == TrendRange.HOUR) {
                    if (end <= noon) close = noon;
                    else open = afternoon;
                }
                long duration = hk && range == TrendRange.FOUR_HOURS ? range.duration + 3_600_000L : range.duration;
                long bucket = Math.min(close, open + ((end - open - 1) / duration + 1) * duration);
                if (interval == 240) {
                    // The closing US bar is only 2.5 hours. Reject unrelated intervals
                    // and do not show this bar before the first four hours have elapsed.
                    if (end != bucket || now < (end == close ? open + duration : open)) continue;
                }
                TrendPoint bar = hk ? new TrendPoint(bucket, Double.parseDouble(fields[1]), Double.parseDouble(fields[3]),
                        Double.parseDouble(fields[4]), Double.parseDouble(fields[2]), Double.parseDouble(fields[5]))
                        : new TrendPoint(bucket, us.optDouble("o"), us.optDouble("h"), us.optDouble("l"),
                                us.optDouble("c"), us.optDouble("v"));
                if (!valid(bar)) continue;
                prior = end;
                TrendPoint first = bars.get(bucket);
                if (first != null) bar = new TrendPoint(bucket, first.open, Math.max(first.high, bar.high),
                        Math.min(first.low, bar.low), bar.close, first.volume + bar.volume);
                bars.put(bucket, bar);
            } catch (DateTimeException | NumberFormatException invalid) { /* Skip malformed rows. */ }
        }
        return checked(bars, range.stockLimit());
    }

    private static boolean valid(TrendPoint bar) {
        return bar.hasCandle() && Double.isFinite(bar.volume) && bar.volume >= 0;
    }

    private static List<TrendPoint> checked(TreeMap<Long, TrendPoint> bars, int limit) throws JSONException {
        if (bars.size() < 2) throw new JSONException("Insufficient stock history");
        while (bars.size() > limit) bars.pollFirstEntry();
        return new ArrayList<>(bars.values());
    }
}
