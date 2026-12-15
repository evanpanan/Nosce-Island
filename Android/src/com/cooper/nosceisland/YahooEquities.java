package com.cooper.nosceisland;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

final class YahooEquities {
    static final String SOURCE = "Yahoo Finance";
    private static final Pattern US = Pattern.compile("stock:(NASDAQ|NYSE):[A-Z][A-Z0-9.-]{0,15}");
    private static final Pattern HK = Pattern.compile("stock:HKEX:[0-9]{1,5}");
    private static final ExecutorService requests = Executors.newFixedThreadPool(4);
    final String ticker;
    private final String currency;
    private final boolean hk;
    private final ZoneId zone;

    static boolean isUS(String id) { return id != null && US.matcher(id).matches(); }
    static boolean supports(String id) {
        return isUS(id) || (id != null && HK.matcher(id).matches() && hkCode(id.substring(11)) != null);
    }

    static String hkCode(String term) {
        String code = term.toLowerCase(Locale.ROOT).replaceFirst("[.]hk$", "");
        if (!code.matches("[0-9]{1,5}")) return null;
        int n = Integer.parseInt(code);
        return n > 0 ? String.format(Locale.US, "%04d", n) : null;
    }

    YahooEquities(String id) {
        if (!supports(id)) throw new IllegalArgumentException("Invalid stock");
        String symbol = id.substring(id.lastIndexOf(':') + 1);
        hk = StockFeed.isHK(id);
        ticker = hk ? hkCode(symbol) + ".HK" : symbol.replace('.', '-');
        currency = hk ? "HKD" : "USD";
        zone = ZoneId.of(hk ? "Asia/Hong_Kong" : "America/New_York");
    }

    // A network may reject the entire Yahoo host. Avoid repeating that wait for
    // every symbol and every refresh, but probe it again after the cooldown.
    private static volatile long retryYahooAt;

    static boolean publicSource(String source) {
        return SOURCE.equals(source) || AlternateEquities.SOURCE.equals(source);
    }

    // Quotes and historical bars can come from different providers on restricted networks.
    // Keep the watchlist price and attribution together, without rewriting another feed's OHLC.
    static MarketData.Quote headlineQuote(MarketData.Quote quote) {
        return quote != null && publicSource(quote.stockSource) && !quote.stale() ? quote : null;
    }

    static String sourceLabel(MarketData.Quote headline, String chartSource, String venue,
                              String quoteTitle, String chartTitle, String suffix) {
        if (headline == null) return (chartSource == null ? venue : chartSource) + suffix;
        if (chartSource == null || chartSource.equals(headline.stockSource)) return headline.stockSource + suffix;
        return quoteTitle + " " + headline.stockSource + suffix + "\n" + chartTitle + " " + chartSource;
    }

    static String download(String url) throws IOException {
        boolean yahoo = url.startsWith("https://query1.finance.yahoo.com/");
        HttpsURLConnection conn = (HttpsURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(3500);
        conn.setReadTimeout(5000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", "NosceIsland/1.0");
        try {
            int status = conn.getResponseCode();
            if (status != 200) {
                if (yahoo && (status == 403 || status == 429)) {
                    retryYahooAt = android.os.SystemClock.elapsedRealtime() + 300_000;
                }
                throw new IOException("Quote HTTP " + status);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                char[] buffer = new char[8192];
                int n;
                while ((n = reader.read(buffer)) != -1) {
                    if (body.length() + n > 2_000_000) throw new IOException("Oversized stock response");
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                    body.append(buffer, 0, n);
                }
                return body.toString();
            }
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException failure) {
            if (yahoo && !Thread.currentThread().isInterrupted()) retryYahooAt = android.os.SystemClock.elapsedRealtime() + 60_000;
            throw failure;
        } finally { conn.disconnect(); }
    }

    private JSONObject fetch(String parameters) throws IOException, JSONException {
        if (android.os.SystemClock.elapsedRealtime() < retryYahooAt) throw new IOException("Yahoo cooling down");
        String body = download("https://query1.finance.yahoo.com/v8/finance/chart/"
                + ticker + "?" + parameters + "&includePrePost=false");
        JSONObject row = new JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0);
        JSONObject meta = row.getJSONObject("meta");
        if (!ticker.equals(meta.optString("symbol")) || !currency.equals(meta.optString("currency"))
                || !zone.getId().equals(meta.optString("exchangeTimezoneName"))) throw new IOException("Wrong instrument");
        return row;
    }

    private static JSONObject regular(JSONObject meta) {
        JSONObject periods = meta.optJSONObject("currentTradingPeriod");
        return periods == null ? null : periods.optJSONObject("regular");
    }

    private MarketData.Quote quote(JSONObject row, boolean daily) throws JSONException {
        JSONObject meta = row.getJSONObject("meta");
        double price = meta.optDouble("regularMarketPrice");
        long now = System.currentTimeMillis();
        long traded = meta.optLong("regularMarketTime") * 1000L;
        if (traded <= 0 || traded > now + 5000 || !Double.isFinite(price) || price <= 0) return null;
        double change = meta.optDouble("regularMarketChangePercent");
        if (daily && !Double.isFinite(change)) {
            JSONArray closes = row.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0).getJSONArray("close");
            double previous = closes.optDouble(closes.length() - 2);
            if (previous > 0) change = (price / previous - 1) * 100;
        }
        JSONObject hours = regular(meta);
        boolean closed = hours != null && (now / 1000 < hours.optLong("start") || now / 1000 >= hours.optLong("end", Long.MAX_VALUE));
        int delay = Math.min(1440, Math.max(0, meta.optInt("exchangeDataDelayedBy"))) * 60;
        return new MarketData.Quote(price, Double.isFinite(change) ? change : null, null, now, traded, delay, closed, SOURCE);
    }

    static Map<String, MarketData.Quote> snapshots(List<String> ids) {
        Map<String, Future<MarketData.Quote>> pending = new LinkedHashMap<>();
        for (String id : ids) {
            pending.put(id, requests.submit(() -> {
                YahooEquities stock = new YahooEquities(id);
                try {
                    MarketData.Quote quote = stock.quote(stock.fetch("interval=1d&range=5d"), true);
                    if (quote != null) return quote;
                } catch (IOException | JSONException unavailable) {
                    if (Thread.currentThread().isInterrupted()) throw unavailable;
                }
                return new AlternateEquities(id).snapshot();
            }));
        }
        Map<String, MarketData.Quote> result = new LinkedHashMap<>();
        for (Map.Entry<String, Future<MarketData.Quote>> request : pending.entrySet()) {
            try {
                MarketData.Quote value = request.getValue().get();
                if (value != null) result.put(request.getKey(), value);
            } catch (InterruptedException interrupted) {
                for (Future<?> item : pending.values()) item.cancel(true);
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException ignored) { /* Keep other symbols when one fails. */ }
        }
        return result;
    }

    static List<MarketData.TrendPoint> history(Context context, String id, MarketData.TrendRange range,
            long previousClose,
            java.util.function.Consumer<MarketData.Quote> onQuote,
            java.util.function.Consumer<String> onSource) throws IOException, JSONException {
        if (PersonalEquities.supports(context, id)) return PersonalEquities.history(context, id, range);
        YahooEquities stock = new YahooEquities(id);
        String parameters;
        switch (range) {
            case QUARTER_HOUR: parameters = "interval=15m&range=1mo"; break;
            case HOUR: parameters = "interval=60m&range=3mo"; break;
            case FOUR_HOURS:
                // Periodic refresh merges into an existing series from this same provider.
                boolean recent = previousClose > System.currentTimeMillis() - 4 * 86_400_000L;
                parameters = "interval=60m&range=" + (recent ? "5d" : "2y");
                break;
            case DAY: parameters = "interval=1d&range=2y"; break;
            case WEEK: parameters = "interval=1d&range=5y"; break;
            default: return Collections.emptyList();
        }
        try {
            JSONObject row = stock.fetch(parameters);
            MarketData.Quote latest = stock.quote(row, range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK);
            List<MarketData.TrendPoint> bars = stock.points(row, range);
            if (bars.size() >= 2) {
                if (latest != null && !Thread.currentThread().isInterrupted()) onQuote.accept(latest);
                onSource.accept(SOURCE);
                return bars;
            }
        } catch (IOException | JSONException unavailable) {
            if (Thread.currentThread().isInterrupted()) throw unavailable;
        }
        return new AlternateEquities(id).history(range, onQuote, onSource);
    }

    static MarketData.TrendPoint applying(MarketData.TrendPoint last, MarketData.Quote quote, MarketData.TrendRange range) {
        if (quote == null || !publicSource(quote.stockSource) || quote.tradedAt > last.time
                || last.time - quote.tradedAt >= range.duration || quote.price == last.close) return last;
        return new MarketData.TrendPoint(last.time, last.open, Math.max(last.high, quote.price),
                Math.min(last.low, quote.price), quote.price, last.volume);
    }

    private static double price(JSONArray series, int index) {
        return Double.parseDouble(Float.toString((float) series.optDouble(index)));
    }

    List<MarketData.TrendPoint> points(JSONObject row, MarketData.TrendRange range) throws JSONException {
        JSONObject meta = row.getJSONObject("meta");
        JSONObject session = regular(meta);
        JSONArray times = row.getJSONArray("timestamp");
        JSONObject series = row.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0);
        JSONArray opens = series.getJSONArray("open"), highs = series.getJSONArray("high"),
                lows = series.getJSONArray("low"), closes = series.getJSONArray("close"), volumes = series.getJSONArray("volume");
        TreeMap<Long, MarketData.TrendPoint> points = new TreeMap<>();
        long now = System.currentTimeMillis(), previous = 0;
        for (int i = 0; i < times.length(); i++) {
            long stamp = times.optLong(i) * 1000L;
            if (stamp <= previous || stamp > now) continue;
            previous = stamp;
            LocalDate day = Instant.ofEpochMilli(stamp).atZone(zone).toLocalDate();
            long open = day.atTime(9,30).atZone(zone).toInstant().toEpochMilli();
            LocalDate endDay = range == MarketData.TrendRange.WEEK ? day.with(DayOfWeek.FRIDAY) : day;
            long end = endDay.atTime(16, hk ? 10 : 0).atZone(zone).toInstant().toEpochMilli();
            if (session != null && session.has("end") && endDay.equals(Instant.ofEpochSecond(session.optLong("start")).atZone(zone).toLocalDate())) {
                end = session.optLong("end") * 1000L;
            }
            if (range != MarketData.TrendRange.DAY && range != MarketData.TrendRange.WEEK) {
                if (stamp < open || stamp >= end) continue;
                end = Math.min(end, open + ((stamp - open) / range.duration + 1) * range.duration);
            }
            MarketData.TrendPoint bar = new MarketData.TrendPoint(end, price(opens, i), price(highs, i),
                    price(lows, i), price(closes, i), volumes.optDouble(i));
            if (!bar.hasCandle() || !Double.isFinite(bar.volume) || bar.volume < 0) continue;
            MarketData.TrendPoint first = points.get(end);
            if (first != null) {
                if (range != MarketData.TrendRange.WEEK && range != MarketData.TrendRange.FOUR_HOURS) continue;
                bar = new MarketData.TrendPoint(end, first.open, Math.max(first.high, bar.high),
                        Math.min(first.low, bar.low), bar.close, first.volume + bar.volume);
            }
            points.put(end, bar);
        }
        while (points.size() > range.stockLimit()) points.pollFirstEntry();
        if (!points.isEmpty()) {
            MarketData.TrendPoint last = points.lastEntry().getValue();
            points.put(last.time, applying(last, quote(row, false), range));
        }
        return new ArrayList<>(points.values());
    }
}
