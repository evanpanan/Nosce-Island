package com.cooper.nosceisland;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class MarketData {
    static final String WATCHLIST_KEY = "watchlist";
    static final String QUOTES_KEY = "quotes";
    private static final String BINANCE = "https://fapi.binance.com";
    private static final long STALE_AFTER_MS = 90_000;
    private static final Object CACHE_LOCK = new Object();
    private static final Map<String, MarkReference> MARK_REFERENCES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, Long> MARK_ATTEMPTS = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class MarkReference {
        final long time;
        final double price;
        MarkReference(long time, double price) {
            this.time = time;
            this.price = price;
        }
    }

    private static final java.util.concurrent.ExecutorService REFERENCE_WORKERS =
            java.util.concurrent.Executors.newFixedThreadPool(4);
    private static final Set<String> REFERENCE_PENDING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static Double binanceChange(String symbol, long markTime, double price) {
        long close = (markTime - 86_400_000L) / 60_000L * 60_000L - 1;
        MarkReference reference = MARK_REFERENCES.get(symbol);
        if ((reference == null || reference.time != close) && REFERENCE_PENDING.add(symbol)) {
            if (Long.valueOf(close).equals(MARK_ATTEMPTS.put(symbol, close))) REFERENCE_PENDING.remove(symbol);
            else REFERENCE_WORKERS.execute(() -> fetchMarkReference(symbol, close));
            reference = MARK_REFERENCES.get(symbol);
        }
        if (reference == null || reference.time > close || close - reference.time >= 180_000) return null;
        double change = (price / reference.price - 1) * 100;
        return Double.isFinite(change) ? change : null;
    }

    private static void fetchMarkReference(String symbol, long close) {
        try {
            JSONArray rows = binanceArray("/fapi/v1/markPriceKlines?symbol=" + Uri.encode(symbol)
                    + "&interval=1m&startTime=" + (close - 59_999) + "&endTime=" + close + "&limit=1");
            JSONArray candle = rows.optJSONArray(0);
            if (candle != null && candle.optLong(6) == close && positive(candle.optDouble(4))) {
                MARK_REFERENCES.put(symbol, new MarkReference(close, candle.getDouble(4)));
            }
        } catch (IOException | JSONException ignored) {
            // An unavailable historical candle must not replace the live mark.
        } finally {
            REFERENCE_PENDING.remove(symbol);
            }
    }

    private final SharedPreferences preferences;
    private final Context app;

    MarketData(Context context) {
        app = context.getApplicationContext();
        preferences = app.getSharedPreferences("market", Context.MODE_PRIVATE);
    }

    void observe(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    void stopObserving(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }

    static final class Asset {
        final String id;
        final String symbol;
        final String venue;

        Asset(String id) {
            this.id = id;
            if (StockFeed.isStock(id)) {
                symbol = id.substring(id.lastIndexOf(':') + 1);
                venue = StockFeed.exchange(id);
                return;
            }
            int colon = id.indexOf(':');
            String ticker = colon < 0 ? id : id.substring(colon + 1);
            symbol = isOKX(id) ? ticker.split("-")[0] : isBinance(id) && ticker.endsWith("USDT") ? ticker.substring(0, ticker.length() - 4) : ticker;
            venue = colon < 0 ? "" : id.substring(0, colon);
        }

        String label(Context context) {
            if (StockFeed.isStock(id)) return venue + (StockFeed.isHK(id) ? " · HKD" : " · USD");
            if (isOKX(id)) return source(id) + " · USDT";
            if (isBinance(id)) return "Binance Futures · " + id.substring(3);
            return venue.isEmpty() ? IslandLanguage.text(context, "Hyperliquid · 永续合约") : id + IslandLanguage.text(context, " · HIP-3 合约");
        }
    }

    enum MarketSort {
        MARKET_CAP("marketCap", "市值"), TURNOVER("turnover", "24h 成交额");

        final String key;
        final String label;
        MarketSort(String key, String label) { this.key = key; this.label = label; }
    }

    static final class Rankings {
        final JSONObject snapshot;
        Rankings(JSONObject snapshot) { this.snapshot = snapshot; }

        boolean hasValues(MarketSort sort) {
            JSONObject values = snapshot.optJSONObject(sort.key);
            return values != null && values.length() > 0;
        }

        double value(Asset asset, MarketSort sort) {
            JSONObject values = snapshot.optJSONObject(sort.key);
            String key = isBinance(asset.id) || isOKX(asset.id) || StockFeed.isStock(asset.id) ? asset.id : "hl:" + asset.id;
            double amount = values == null ? -1 : values.optDouble(key, -1);
            return Double.isFinite(amount) && amount >= 0 ? amount : -1;
        }

        String label(Asset asset, MarketSort sort, Locale locale) {
            double amount = value(asset, sort);
            if (amount < 0) return "—";
            android.icu.text.CompactDecimalFormat compact = android.icu.text.CompactDecimalFormat.getInstance(
                    locale, android.icu.text.CompactDecimalFormat.CompactStyle.SHORT);
            compact.setMaximumSignificantDigits(4);
            return compact.format(amount) + (StockFeed.isHK(asset.id) ? " HKD" : sort == MarketSort.TURNOVER && (isBinance(asset.id) || isOKX(asset.id)) ? " USDT" : " USD");
        }

        boolean recentFor(long seconds) {
            long age = System.currentTimeMillis() / 1000 - snapshot.optLong("updatedAt");
            return age >= 0 && age < seconds;
        }
    }

    Rankings cachedRankings() {
        return new Rankings(readObject(preferences.getString("rankings", "{}")));
    }

    Rankings refreshRankings(boolean force) {
        Rankings cached = cachedRankings();
        if (!force && cached.recentFor(300) && cached.hasValues(MarketSort.MARKET_CAP)
                && cached.hasValues(MarketSort.TURNOVER)) return cached;
        try {
            String body = response("https://island.nosce.xyz/api/public/market-rankings", null, 22_000);
            Rankings latest = new Rankings(new JSONObject(body));
            if (!latest.recentFor(1800) || latest.snapshot.optLong("updatedAt") < cached.snapshot.optLong("updatedAt")
                    || (!latest.hasValues(MarketSort.MARKET_CAP) && !latest.hasValues(MarketSort.TURNOVER))) return cached;
            for (MarketSort sort : MarketSort.values()) {
                if (!latest.hasValues(sort) && cached.hasValues(sort)) {
                    latest.snapshot.put(sort.key, cached.snapshot.getJSONObject(sort.key));
                }
            }
            preferences.edit().putString("rankings", latest.snapshot.toString()).apply();
            return latest;
        } catch (IOException | JSONException ignored) { return cached; }
    }

    static boolean isOnline(Context context) {
        ConnectivityManager network = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        return network == null || network.getActiveNetwork() != null;
    }

    static String quoteStatus(Context context, Quote quote, boolean reconnecting) {
        if (reconnecting) return IslandLanguage.text(context, "正在重连");
        if (quote == null) return IslandLanguage.text(context, "正在连接");
        return quote.stale() ? IslandLanguage.text(context, "数据暂未更新") : null;
    }

    static final class Quote {
        final double price;
        final Double change, movement;
        final long receivedAt, tradedAt;
        final int delay;
        final boolean closed;
        final String stockSource;

        Quote(double price, Double change, long receivedAt) { this(price, change, null, receivedAt); }

        Quote(double price, Double change, Double movement, long receivedAt) {
            this(price, change, movement, receivedAt, receivedAt, 0, false, "");
        }

        Quote(double price, Double change, Double movement, long receivedAt, long tradedAt, int delay, boolean closed, String stockSource) {
            this.stockSource = stockSource;
            this.tradedAt = tradedAt;
            this.delay = delay;
            this.closed = closed;
            this.price = price;
            this.movement = movement;
            this.change = change;
            this.receivedAt = receivedAt;
        }

        long freshnessRemainingMs() {
            // Tencent flags delayed data without an exact lag. Allow a bounded
            // trade lag, but still expire failed polls after the normal 90 s.
            long allowance = AlternateEquities.SOURCE.equals(stockSource) ? 20 * 60_000L : delay * 1000L;
            long reference = closed ? receivedAt : Math.min(receivedAt, tradedAt + allowance);
            return reference + STALE_AFTER_MS - System.currentTimeMillis();
        }

        boolean supersedes(Quote previous) {
            return supersedes(previous.receivedAt, previous.tradedAt, previous.stockSource, previous.delay);
        }

        boolean supersedes(long received, long traded, String source, int priorDelay) {
            if (YahooEquities.publicSource(stockSource) && YahooEquities.publicSource(source)) {
                // A slower fallback must not displace the primary feed for the same trade.
                if (tradedAt != traded) return tradedAt > traded;
                if (!stockSource.equals(source) && receivedAt - received < STALE_AFTER_MS) {
                    return YahooEquities.SOURCE.equals(stockSource) && receivedAt >= received;
                }
                return receivedAt >= received;
            }
            if (!stockSource.equals(source) || delay != priorDelay) return receivedAt > received;
            return receivedAt >= received && tradedAt >= traded;
        }

        String stockNote(Context context) {
            if (delay > 0) {
                String duration = delay % 60 == 0 ? delay / 60 + "m" : delay + "s";
                return IslandLanguage.text(context, "延迟 ") + duration;
            }
            if (closed) return IslandLanguage.text(context, "休市");
            return AlternateEquities.SOURCE.equals(stockSource) ? IslandLanguage.text(context, "可能延迟") : "";
        }

        String stockChange(Context context) {
            String note = stockNote(context);
            return (note.isEmpty() ? "" : note + " ") + percentageLabel();
        }

        boolean stale() { return freshnessRemainingMs() <= 0; }

        String amountLabel() {
            String pattern = price >= 1 ? "#,##0.00" : price >= 0.00000001 ? "0.0000####" : "0.00E0";
            return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US)).format(price);
        }

        String priceLabel(String id) {
            String amount = amountLabel();
            if (StockFeed.isHK(id)) return "HK$" + amount;
            if (!isBinance(id) && !isOKX(id)) return "$" + amount;
            return amount + (id.matches("bn:HK[0-9]+USDT") ? " HKD" : " USDT");
        }

        String changeLabel() {
            return change == null ? "—" : "24h " + percentageLabel();
        }

        String percentageLabel() {
            return change == null ? "—" : String.format(Locale.US, "%+.2f%%", change);
        }

        String timeLabel() {
            String pattern = System.currentTimeMillis() - tradedAt >= 86_400_000L ? "MM-dd HH:mm:ss" : "HH:mm:ss";
            return new SimpleDateFormat(pattern, Locale.getDefault()).format(new Date(tradedAt));
        }
    }

    List<String> watchlist() {
        Set<String> ids = new LinkedHashSet<>();
        JSONArray stored = readArray(preferences.getString(WATCHLIST_KEY, "[\"BTC\"]"));
        for (int i = 0; i < stored.length(); i++) {
            String id = stored.optString(i);
            if (!id.isEmpty()) ids.add(id);
        }
        return new ArrayList<>(ids);
    }

    static final String HIDDEN_FLOATING = "hidden-floating";
    Set<String> hiddenFloating() {
        return new LinkedHashSet<>(preferences.getStringSet(HIDDEN_FLOATING, Collections.emptySet()));
    }

    void saveHiddenFloating(Set<String> hidden) {
        preferences.edit().putStringSet(HIDDEN_FLOATING, hidden).apply();
    }

    List<String> floatingWatchlist() {
        List<String> ids = watchlist();
        ids.removeAll(hiddenFloating());
        return new ArrayList<>(ids.subList(0, Math.min(ids.size(), BenefitClient.floatingLimit(app))));
    }

    void saveWatchlist(List<String> ids) {
        preferences.edit().putString(WATCHLIST_KEY,
                new JSONArray(ids).toString()).apply();
    }

    List<Asset> cachedDirectory() {
        JSONArray stored = readArray(preferences.getString("directory", "[]"));
        List<Asset> result = new ArrayList<>();
        for (int i = 0; i < stored.length(); i++) {
            String id = stored.optString(i);
            if (!id.isEmpty()) result.add(new Asset(id));
        }
        return result;
    }

    List<Asset> refreshDirectory() throws IOException, JSONException {
        Map<String, Asset> assets = new LinkedHashMap<>();
        List<Asset> cached = cachedDirectory();
        IOException primaryFailure = null;
        boolean refreshed = false;
        try {
            JSONArray metas = new JSONArray(request(new JSONObject().put("type", "allPerpMetas")));
            for (int i = 0; i < metas.length(); i++) addAssets(assets, metas.getJSONObject(i), "");
            refreshed = !assets.isEmpty();
        } catch (IOException | JSONException error) {
            primaryFailure = new IOException("Hyperliquid directory unavailable", error);
            for (Asset entry : cached) if (!isBinance(entry.id) && !isOKX(entry.id)) assets.put(entry.id, entry);
            for (String venue : new String[]{"", "xyz"}) {
                try {
                    JSONObject meta = new JSONObject(request(new JSONObject().put("type", "meta").put("dex", venue)));
                    addAssets(assets, meta, venue);
                    refreshed |= meta.getJSONArray("universe").length() > 0;
                } catch (IOException | JSONException ignored) {
                    // Leave each venue's cached assets available if its individual request fails.
                }
            }
        }
        try {
            JSONArray list = binanceObject("/fapi/v1/exchangeInfo").getJSONArray("symbols");
            for (int i = 0; i < list.length(); i++) {
                JSONObject raw = list.optJSONObject(i);
                if (raw == null || !"TRADING".equals(raw.optString("status"))
                        || !"USDT".equals(raw.optString("quoteAsset"))) continue;
                String kind = raw.optString("underlyingType");
                String contractType = raw.optString("contractType");
                boolean equity = "EQUITY".equals(kind) || "HK_EQUITY".equals(kind);
                boolean cryptoPerpetual = "COIN".equals(kind) && "PERPETUAL".equals(contractType);
                boolean equityPerpetual = equity && ("PERPETUAL".equals(contractType) || "TRADIFI_PERPETUAL".equals(contractType));
                if (!cryptoPerpetual && !equityPerpetual) continue;
                String symbol = raw.optString("symbol");
                if (symbol.isEmpty()) continue;
                String id = "bn:" + symbol;
                assets.put(id, new Asset(id));
            }
            refreshed |= list.length() > 0;
        } catch (IOException | JSONException ignored) {
            for (Asset entry : cached) if (isBinance(entry.id)) assets.put(entry.id, entry);
        }
        try {
            JSONArray list = new JSONArray(response(PUBLIC + "okx-markets", null));
            for (int i = 0; i < list.length(); i++) {
                String name = list.getString(i);
                if (!name.matches("[A-Z0-9]{1,30}-USDT(-SWAP)?")) continue;
                String id = "okx:" + name;
                assets.put(id, new Asset(id));
                refreshed = true;
            }
        } catch (IOException | JSONException unavailable) {
            for (Asset entry : cached) if (isOKX(entry.id)) assets.put(entry.id, entry);
        }
        if (!refreshed || assets.isEmpty()) {
            if (primaryFailure != null) throw primaryFailure;
            throw new IOException("No updated public market directory");
        }

        List<Asset> sorted = new ArrayList<>(assets.values());
        sorted.sort(Comparator.comparing((Asset asset) -> asset.symbol).thenComparing(asset -> asset.id));
        JSONArray encoded = new JSONArray();
        for (Asset asset : sorted) encoded.put(asset.id);
        preferences.edit().putString("directory", encoded.toString()).apply();
        return sorted;
    }

    private void addAssets(Map<String, Asset> assets, JSONObject meta, String venue) throws JSONException {
        JSONArray universe = meta.getJSONArray("universe");
        for (int i = 0; i < universe.length(); i++) {
            JSONObject raw = universe.getJSONObject(i);
            String id = qualified(raw.getString("name"), venue);
            if (!id.isEmpty() && !raw.optBoolean("isDelisted")) assets.put(id, new Asset(id));
        }
    }

    Map<String, Quote> cachedQuotes(Collection<String> ids) {
        JSONObject store = readObject(preferences.getString(QUOTES_KEY, "{}"));
        Map<String, Quote> result = new LinkedHashMap<>();
        for (String id : ids) {
            JSONObject entry = store.optJSONObject(id);
            if (entry == null) continue;
            if (YahooEquities.isUS(id) && PersonalEquities.enabled(app) != entry.optBoolean("personalIEX")) continue;
            double price = entry.optDouble("price", Double.NaN);
            double change = entry.optDouble("change", Double.NaN);
            long receivedAt = entry.optLong("receivedAt", 0);
            if (YahooEquities.supports(id) && !entry.optBoolean("personalIEX")
                    && !YahooEquities.publicSource(entry.optString("stockSource"))) continue;
            if (positive(price) && receivedAt > 0) {
                double movement = entry.optDouble("movement", Double.NaN);
                result.put(id, new Quote(price, Double.isFinite(change) ? change : null,
                        Double.isFinite(movement) ? movement : null, receivedAt,
                        entry.optLong("tradedAt", receivedAt), entry.optInt("delay"), entry.optBoolean("closed"), entry.optString("stockSource")));
            }
        }
        return result;
    }

    Set<String> refreshQuotes(List<String> ids) {
        if (!isOnline(app)) return Collections.emptySet();
        Set<String> requested = new LinkedHashSet<>(ids);
        Set<String> venues = new LinkedHashSet<>();
        Set<String> updated = new LinkedHashSet<>();
        for (String id : ids) if (!isBinance(id) && !isOKX(id) && !StockFeed.isStock(id)) venues.add(new Asset(id).venue);
        for (String venue : venues) {
            try {
                JSONArray snapshot = new JSONArray(request(new JSONObject().put("type", "metaAndAssetCtxs").put("dex", venue)));
                JSONArray universe = snapshot.getJSONObject(0).getJSONArray("universe");
                JSONArray contexts = snapshot.getJSONArray(1);
                if (universe.length() != contexts.length()) continue;
                Map<String, Quote> quotes = new LinkedHashMap<>();
                long receivedAt = System.currentTimeMillis();
                for (int row = 0; row < universe.length(); row++) {
                    JSONObject asset = universe.getJSONObject(row);
                    String id = qualified(asset.getString("name"), venue);
                    if (!requested.contains(id) || asset.optBoolean("isDelisted")) continue;
                    JSONObject market = contexts.getJSONObject(row);
                    double price = market.optDouble("markPx", Double.NaN);
                    double previous = market.optDouble("prevDayPx", Double.NaN);
                    if (!positive(price)) continue;
                    double change = positive(previous) ? (price / previous - 1) * 100 : Double.NaN;
                    quotes.put(id, new Quote(price, Double.isFinite(change) ? change : null, receivedAt));
                }
                saveQuotes(quotes);
                updated.addAll(quotes.keySet());
            } catch (IOException | JSONException ignored) {
                // Preserve each watchlist asset's latest successful snapshot.
            }
        }
        List<String> okx = new ArrayList<>();
        for (String id : requested) if (isOKX(id)) okx.add(id.substring(4));
        for (int start = 0; start < okx.size(); start += 24) {
            List<String> batch = okx.subList(start, Math.min(start + 24, okx.size()));
            try {
                String names = Uri.encode(String.join(",", batch));
                JSONObject rows = new JSONObject(response(PUBLIC + "chart-quotes?market=okx&symbols=" + names, null));
                long now = System.currentTimeMillis();
                Map<String, Quote> quotes = new LinkedHashMap<>();
                for (String name : batch) {
                    JSONObject tick = rows.optJSONObject(name);
                    if (tick == null) continue;
                    double last = tick.optDouble("price"), prev = tick.optDouble("previous");
                    long ts = tick.optLong("ts");
                    if (!positive(last) || !positive(prev) || ts < now - 90000 || ts > now + 5000) continue;
                    quotes.put("okx:" + name, new Quote(last, (last/prev-1)*100, null, now, ts, 0, false, ""));
                }
                saveQuotes(quotes);
                updated.addAll(quotes.keySet());
            } catch (IOException | JSONException unavailable) {
                // Preserve the last valid snapshot; other venues are independent.
            }
        }
        Set<String> symbols = new LinkedHashSet<>();
        for (String id : requested) if (isBinance(id)) symbols.add(id.substring(3));
        if (symbols.size() >= 3) {
            try {
                JSONArray marks = binanceArray("/fapi/v1/premiumIndex");
                long received = System.currentTimeMillis();
                Map<String, Quote> quotes = new LinkedHashMap<>();
                for (int i = 0; i < marks.length(); i++) {
                    JSONObject mark = marks.optJSONObject(i);
                    if (mark == null || !symbols.contains(mark.optString("symbol"))) continue;
                    addBinanceQuote(quotes, mark.optString("symbol"), mark, received);
                }
                saveQuotes(quotes);
                updated.addAll(quotes.keySet());
            } catch (IOException | JSONException ignored) {
                // The current cache remains usable when the exchange is unreachable.
            }
        } else {
            Map<String, Quote> quotes = new LinkedHashMap<>();
            for (String symbol : symbols) {
                try {
                    JSONObject mark = binanceObject("/fapi/v1/premiumIndex?symbol=" + Uri.encode(symbol));
                    addBinanceQuote(quotes, symbol, mark, System.currentTimeMillis());
                } catch (IOException ignored) { }
            }
            try {
                saveQuotes(quotes);
                updated.addAll(quotes.keySet());
            } catch (JSONException ignored) { }
        }
        List<String> stocks = new ArrayList<>();
        for (String id : requested) if (StockFeed.isStock(id)) stocks.add(id);
        if (!stocks.isEmpty()) {
            StockFeed feed = new StockFeed(new BenefitClient(app));
            Map<String, Quote> saved = cachedQuotes(stocks);
            stocks.removeIf(id -> {
                Quote quote = saved.get(id);
                if (quote == null || quote.stale() || System.currentTimeMillis() - quote.receivedAt >= 15_000) return false;
                updated.add(id);
                return true;
            });
            if (PersonalEquities.enabled(app)) {
                List<String> personal = new ArrayList<>();
                for (String id : stocks) if (YahooEquities.isUS(id)) personal.add(id);
                stocks.removeIf(YahooEquities::isUS);
                for (int i = 0; i < personal.size(); i += 100) {
                    try {
                        Map<String, Quote> direct = PersonalEquities.snapshots(app,
                                personal.subList(i, Math.min(i + 100, personal.size())));
                        if (!PersonalEquities.enabled(app)) break;
                        saveQuotes(direct, true);
                        updated.addAll(direct.keySet());
                    } catch (IOException | JSONException ignored) { break; }
                }
            }
            List<String> yahoo = new ArrayList<>();
            for (String id : stocks) if (YahooEquities.supports(id)) yahoo.add(id);
            stocks.removeIf(YahooEquities::supports);
            for (int i = 0; i < yahoo.size() && !Thread.currentThread().isInterrupted(); i += 4) {
                Map<String, Quote> result = YahooEquities.snapshots(yahoo.subList(i, Math.min(i + 4, yahoo.size())));
                try {
                    saveQuotes(result);
                    updated.addAll(result.keySet());
                } catch (JSONException ignored) { }
            }
            for (int start = 0; start < stocks.size(); start += 8) {
                try {
                    Map<String, Quote> result = feed.quotes(stocks.subList(start, Math.min(start + 8, stocks.size())));
                    saveQuotes(result);
                    updated.addAll(result.keySet());
                } catch (BenefitClient.Failure error) {
                    if (error.status != 422) break;
                } catch (IOException | JSONException ignored) { break; }
            }
        }
        return updated;
    }

    private void addBinanceQuote(Map<String, Quote> quotes, String symbol, JSONObject mark,
                                long received) {
        double price = mark.optDouble("markPrice", Double.NaN);
        long time = mark.optLong("time");
        if (!symbol.equals(mark.optString("symbol")) || !positive(price)
                || time <= received - STALE_AFTER_MS || time > received + 5_000) return;
        quotes.put("bn:" + symbol, new Quote(price, binanceChange(symbol, time, price), null, received, time, 0, false, ""));
    }

    enum TrendRange {
        QUARTER_HOUR("15分钟", "15m", 15, 1),
        HOUR("1小时", "1h", 60, 4),
        FOUR_HOURS("4小时", "4h", 240, 14),
        DAY("日", "1d", 1_440, 90),
        WEEK("周", "1w", 10_080, 546);

        final String title;
        final String interval;
        final long window;
        final long duration;

        // Two regular-session bars per day, for up to two trading years.
        int stockLimit() { return this == FOUR_HOURS ? 1024 : 512; }

        TrendRange(String title, String interval, int minutes, int days) {
            this.title = title;
            this.interval = interval;
            this.duration = minutes * 60_000L;
            this.window = days * 86_400_000L;
        }
    }

    static final class TrendPoint {
        final long time;
        final double open, high, low, close, volume;

        TrendPoint(long time, double open, double high, double low, double close, double volume) {
            this.time = time;
            this.open = open;
            this.high = high;
            this.low = low;
            this.close = close;
            this.volume = volume;
        }

        boolean hasCandle() {
            return positive(open) && positive(high) && positive(low)
                    && low <= Math.min(open, close) && high >= Math.max(open, close);
        }
    }

    static List<TrendPoint> trend(String id, TrendRange range) throws IOException, JSONException {
        return trend(id, range, 0);
    }

    static List<TrendPoint> trend(String id, TrendRange range, long latestClose) throws IOException, JSONException {
        return trendPage(id, range, latestClose, 0);
    }

    static List<TrendPoint> trendPage(String id, TrendRange range, long latestClose, long firstClose)
            throws IOException, JSONException {
        // Both APIs select by opening time. Chart timestamps are inclusive closes.
        long end = firstClose > 0 ? firstClose - range.duration : System.currentTimeMillis();
        long begin = Math.max(end - 300 * range.duration + 1, latestClose - 2 * range.duration);
        long latestPossibleClose = firstClose > 0 ? end : end + range.duration;
        Map<Long, TrendPoint> points = new TreeMap<>();
        if (isOKX(id)) {
            String name = id.substring(4);
            String url = PUBLIC + "candles?market=okx&symbol=" + Uri.encode(name) + "&interval=" + range.interval;
            JSONObject page = new JSONObject(response(url + (firstClose > 0 ? "&before=" + (end+1) : ""), null));
            if (!"okx".equals(page.getString("market")) || !name.equals(page.getString("symbol"))
                    || !range.interval.equals(page.getString("interval"))) throw new IOException("Wrong candle market");
            JSONArray rows = page.getJSONArray("bars");
            for (int i = 0; i < rows.length(); i++) {
                JSONArray bar = rows.getJSONArray(i);
                long time = bar.getLong(0);
                if (time > end || time <= 0) continue;
                addPoint(points, begin, latestPossibleClose, time + range.duration - 1,
                        bar.getDouble(1), bar.getDouble(2), bar.getDouble(3), bar.getDouble(4), bar.getDouble(5));
            }
        } else if (isBinance(id)) {
            JSONArray candles = binanceArray("/fapi/v1/klines?symbol=" + Uri.encode(id.substring(3))
                    + "&interval=" + range.interval + "&startTime=" + begin + "&endTime=" + end);
            for (int row = 0; row < candles.length(); row++) {
                JSONArray candle = candles.optJSONArray(row);
                if (candle == null) continue;
                addPoint(points, begin, latestPossibleClose, candle.optLong(6),
                        candle.optDouble(1, Double.NaN), candle.optDouble(2, Double.NaN),
                        candle.optDouble(3, Double.NaN), candle.optDouble(4, Double.NaN), candle.optDouble(5, Double.NaN));
            }
        } else {
            JSONObject query = new JSONObject().put("coin", id).put("interval", range.interval)
                    .put("startTime", begin).put("endTime", end);
            JSONArray candles = new JSONArray(request(new JSONObject().put("type", "candleSnapshot").put("req", query)));
            for (int row = 0; row < candles.length(); row++) {
                JSONObject candle = candles.optJSONObject(row);
                if (candle == null || !id.equals(candle.optString("s"))) continue;
                addPoint(points, begin, latestPossibleClose, candle.optLong("T"),
                        candle.optDouble("o", Double.NaN), candle.optDouble("h", Double.NaN),
                        candle.optDouble("l", Double.NaN), candle.optDouble("c", Double.NaN), candle.optDouble("v", Double.NaN));
            }
        }
        return new ArrayList<>(points.values());
    }

    private static void addPoint(Map<Long, TrendPoint> points, long begin, long end, long time,
                                 double open, double high, double low, double close, double volume) {
        if (time >= begin && time <= end && positive(close)) {
            points.put(time, new TrendPoint(time, open, high, low, close, volume));
        }
    }

    private static final String PUBLIC = "https://island.nosce.xyz/api/public/";
    static boolean isOKX(String id) { return id.startsWith("okx:"); }
    static boolean perpetual(String id) {
        return !StockFeed.isStock(id) && (!isOKX(id) || id.endsWith("-SWAP"));
    }

    static JSONObject statistics(String id, TrendRange range) throws IOException, JSONException {
        String market = isOKX(id) ? "okx" : isBinance(id) ? "bn" : "crypto";
        String symbol = isOKX(id) ? id.substring(4) : isBinance(id) ? id.substring(3) : id;
        JSONObject stats = new JSONObject(response(PUBLIC + "contract-stats?market=" + market + "&symbol=" +
                Uri.encode(symbol) + "&interval=" + range.interval, null, 8000));
        if (!market.equals(stats.getString("market")) || !symbol.equals(stats.getString("symbol"))
                || !range.interval.equals(stats.getString("interval"))
                || Math.abs(stats.getLong("sampledAt") - System.currentTimeMillis()) > 120000)
            throw new IOException("Stale contract statistics");
        return stats;
    }

    static boolean isBinance(String id) { return id.startsWith("bn:"); }

    static String source(String id) { return isOKX(id) ? (perpetual(id) ? "OKX Swap" : "OKX Spot") : StockFeed.isStock(id) ? StockFeed.exchange(id) : isBinance(id) ? "Binance Futures" : "Hyperliquid"; }

    void acceptStockQuote(String id, Quote quote) throws JSONException {
        if (YahooEquities.publicSource(quote.stockSource) && watchlist().contains(id)) {
            saveQuotes(Collections.singletonMap(id, quote));
        }
    }

    private void saveQuotes(Map<String, Quote> quotes) throws JSONException {
        saveQuotes(quotes, false);
    }

    private void saveQuotes(Map<String, Quote> quotes, boolean personal) throws JSONException {
        if (quotes.isEmpty()) return;
        synchronized (CACHE_LOCK) {
            JSONObject store = readObject(preferences.getString(QUOTES_KEY, "{}"));
            JSONObject bounded = new JSONObject();
            for (String id : watchlist()) {
                Quote quote = quotes.get(id);
                JSONObject original = store.optJSONObject(id);
                if (YahooEquities.isUS(id)) {
                    boolean local = PersonalEquities.enabled(app);
                    if (original != null && original.optBoolean("personalIEX") != local) original = null;
                    if (personal != local) quote = null;
                }
                if (quote != null && (original == null || quote.supersedes(original.optLong("receivedAt"),
                        original.optLong("tradedAt"), original.optString("stockSource"), original.optInt("delay")))) {
                    JSONObject entry = new JSONObject().put("price", quote.price).put("receivedAt", quote.receivedAt);
                    if (personal) entry.put("personalIEX", true);
                    if (StockFeed.isStock(id)) entry.put("tradedAt", quote.tradedAt)
                            .put("delay", quote.delay).put("closed", quote.closed).put("stockSource", quote.stockSource);
                    if (quote.change != null) entry.put("change", quote.change);
                    if (original != null && quote.stockSource.equals(original.optString("stockSource"))
                            && quote.delay == original.optInt("delay") && quote.receivedAt - original.optLong("receivedAt") < STALE_AFTER_MS) {
                        double prior = original.optDouble("price", Double.NaN);
                        double movement = quote.price == prior ? original.optDouble("movement", Double.NaN) : quote.price - prior;
                        if (positive(prior) && Double.isFinite(movement)) entry.put("movement", movement);
                    }
                    bounded.put(id, entry);
                } else if (original != null) {
                    bounded.put(id, original);
                }
            }
            preferences.edit().putString(QUOTES_KEY, bounded.toString()).apply();
        }
    }

    private static String qualified(String id, String venue) {
        return venue.isEmpty() || id.contains(":") ? id : venue + ":" + id;
    }
    private static boolean positive(double value) { return Double.isFinite(value) && value > 0; }

    private static JSONArray readArray(String raw) {
        try { return new JSONArray(raw); }
        catch (JSONException error) { return new JSONArray(); }
    }

    private static JSONObject readObject(String raw) {
        try { return new JSONObject(raw); }
        catch (JSONException error) { return new JSONObject(); }
    }

    private static String request(JSONObject message) throws IOException {
        return response("https://api.hyperliquid.xyz/info", message.toString());
    }

    private static volatile long preferRelayUntil;

    private static JSONObject binanceObject(String path) throws IOException {
        return (JSONObject) binance(path, false);
    }

    private static JSONArray binanceArray(String path) throws IOException {
        return (JSONArray) binance(path, true);
    }

    private static Object binance(String path, boolean array) throws IOException {
        String relay = PUBLIC + "binance?feed=" + path.substring("/fapi/v1/".length()).replace('?', '&');
        boolean relayFirst = android.os.SystemClock.elapsedRealtime() < preferRelayUntil;
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean useRelay = (attempt == 0) == relayFirst;
            try {
                String raw = response(useRelay ? relay : BINANCE + path, null, useRelay ? 6500 : 3000);
                Object value;
                if (array) {
                    JSONArray rows = new JSONArray(raw);
                    if (path.endsWith("premiumIndex")) {
                        boolean fresh = false;
                        for (int i = 0; i < rows.length(); i++) {
                            if (validMark(rows.optJSONObject(i), null)) { fresh = true; break; }
                        }
                        if (!fresh) throw new IOException("Empty Binance marks");
                    } else if (rows.length() > 0 && rows.getJSONArray(0).length() < 7) {
                        throw new IOException("Invalid Binance candle");
                    }
                    value = rows;
                } else {
                    JSONObject row = new JSONObject(raw);
                    if (path.endsWith("exchangeInfo")) {
                        if (row.getJSONArray("symbols").length() == 0) throw new IOException("Empty Binance markets");
                    } else if (!validMark(row, Uri.parse(path).getQueryParameter("symbol"))) {
                        throw new IOException("Invalid Binance mark");
                    }
                    value = row;
                }
                if (!useRelay) preferRelayUntil = 0;
                return value;
            } catch (IOException | JSONException unavailable) {
                if (!useRelay) preferRelayUntil = android.os.SystemClock.elapsedRealtime() + 60_000;
                if (Thread.currentThread().isInterrupted()) break;
            }
        }
        throw new IOException("Binance snapshot unavailable");
    }

    private static boolean validMark(JSONObject mark, String symbol) {
        if (mark == null || (symbol != null && !symbol.equals(mark.optString("symbol")))) return false;
        long age = System.currentTimeMillis() - mark.optLong("time");
        return age >= -5000 && age < STALE_AFTER_MS && positive(mark.optDouble("markPrice"));
    }

    private static String response(String url, String payload) throws IOException {
        return response(url, payload, 4_000);
    }

    private static String response(String url, String payload, int readTimeout) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(3_000);
            connection.setReadTimeout(readTimeout);
            connection.setInstanceFollowRedirects(false);
            if (payload != null) {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                byte[] request = payload.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(request.length);
                try (OutputStream body = connection.getOutputStream()) { body.write(request); }
            }
            if (connection.getResponseCode() != 200) throw new IOException("Market HTTP " + connection.getResponseCode());
            try (InputStream stream = connection.getInputStream(); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int read; (read = stream.read(buffer)) != -1;) {
                    if (data.size() + read > 2 * 1024 * 1024) throw new IOException("Oversized market response");
                    data.write(buffer, 0, read);
                }
                return new String(data.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }
}
