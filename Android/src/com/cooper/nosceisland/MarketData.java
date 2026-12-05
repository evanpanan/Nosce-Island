package com.cooper.nosceisland;

import android.content.Context;
import android.content.SharedPreferences;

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
    static final int WATCH_LIMIT = 3;
    static final String WATCHLIST_KEY = "watchlist";
    static final String QUOTES_KEY = "quotes";
    private static final long STALE_AFTER_MS = 90_000;
    private static final Object CACHE_LOCK = new Object();
    private final SharedPreferences preferences;

    MarketData(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences("market", Context.MODE_PRIVATE);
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
            int colon = id.indexOf(':');
            symbol = colon < 0 ? id : id.substring(colon + 1);
            venue = colon < 0 ? "" : id.substring(0, colon);
        }

        String label() { return venue.isEmpty() ? "Hyperliquid · 永续合约" : id + " · HIP-3 合约"; }
    }

    static final class Quote {
        final double price;
        final Double change;
        final long receivedAt;

        Quote(double price, Double change, long receivedAt) {
            this.price = price;
            this.change = change;
            this.receivedAt = receivedAt;
        }

        boolean stale() { return System.currentTimeMillis() - receivedAt >= STALE_AFTER_MS; }

        String priceLabel() {
            String pattern = price >= 1 ? "#,##0.00" : price >= 0.00000001 ? "0.0000####" : "0.00E0";
            return "$" + new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US)).format(price);
        }

        String changeLabel() {
            return change == null ? "—" : String.format(Locale.US, "24h %+.2f%%", change);
        }

        String timeLabel() {
            String pattern = System.currentTimeMillis() - receivedAt >= 86_400_000L ? "MM-dd HH:mm:ss" : "HH:mm:ss";
            return new SimpleDateFormat(pattern, Locale.getDefault()).format(new Date(receivedAt));
        }
    }

    List<String> watchlist() {
        List<String> ids = new ArrayList<>();
        JSONArray stored = readArray(preferences.getString(WATCHLIST_KEY, "[\"BTC\"]"));
        for (int i = 0; i < stored.length() && ids.size() < WATCH_LIMIT; i++) {
            String id = stored.optString(i);
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        }
        if (ids.isEmpty()) ids.add("BTC");
        return ids;
    }

    void saveWatchlist(List<String> ids) {
        preferences.edit().putString(WATCHLIST_KEY, new JSONArray(ids).toString()).apply();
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
        try {
            JSONArray metas = new JSONArray(request(new JSONObject().put("type", "allPerpMetas")));
            for (int i = 0; i < metas.length(); i++) addAssets(assets, metas.getJSONObject(i), "");
        } catch (IOException | JSONException error) {
            for (Asset entry : cachedDirectory()) assets.put(entry.id, entry);
            for (String venue : new String[]{"", "xyz"}) {
                try {
                    JSONObject meta = new JSONObject(request(new JSONObject().put("type", "meta").put("dex", venue)));
                    addAssets(assets, meta, venue);
                } catch (IOException | JSONException ignored) {
                    // Leave each venue's cached assets available if its individual request fails.
                }
            }
            if (assets.isEmpty()) throw error;
        }
        if (assets.isEmpty()) throw new IOException("Empty public market directory");

        List<Asset> sorted = new ArrayList<>(assets.values());
        sorted.sort(Comparator.comparing((Asset asset) -> asset.symbol).thenComparing(asset -> asset.id));
        JSONArray cached = new JSONArray();
        for (Asset asset : sorted) cached.put(asset.id);
        preferences.edit().putString("directory", cached.toString()).apply();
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
            double price = entry.optDouble("price", Double.NaN);
            double change = entry.optDouble("change", Double.NaN);
            long receivedAt = entry.optLong("receivedAt", 0);
            if (positive(price) && receivedAt > 0) {
                result.put(id, new Quote(price, Double.isFinite(change) ? change : null, receivedAt));
            }
        }
        return result;
    }

    Set<String> refreshQuotes(List<String> ids) {
        Set<String> venues = new LinkedHashSet<>();
        Set<String> updated = new LinkedHashSet<>();
        for (String id : ids) venues.add(new Asset(id).venue);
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
                    if (!ids.contains(id) || asset.optBoolean("isDelisted")) continue;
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
        return updated;
    }

    enum TrendRange {
        DAY("24 小时", "15m", 1), WEEK("7 天", "4h", 7);

        final String title;
        final String interval;
        final long window;

        TrendRange(String title, String interval, int days) {
            this.title = title;
            this.interval = interval;
            this.window = days * 86_400_000L;
        }
    }

    static final class TrendPoint {
        final long time;
        final double close;

        TrendPoint(long time, double close) {
            this.time = time;
            this.close = close;
        }
    }

    static List<TrendPoint> trend(String id, TrendRange range) throws IOException, JSONException {
        long end = System.currentTimeMillis();
        long begin = end - range.window;
        JSONObject query = new JSONObject().put("coin", id).put("interval", range.interval)
                .put("startTime", begin).put("endTime", end);
        JSONArray candles = new JSONArray(request(new JSONObject().put("type", "candleSnapshot").put("req", query)));
        Map<Long, TrendPoint> points = new TreeMap<>();
        for (int row = 0; row < candles.length(); row++) {
            JSONObject candle = candles.optJSONObject(row);
            if (candle == null || !id.equals(candle.optString("s"))) continue;
            long time = candle.optLong("T");
            double close = candle.optDouble("c", Double.NaN);
            if (time >= begin && time <= end && positive(close)) points.put(time, new TrendPoint(time, close));
        }
        return new ArrayList<>(points.values());
    }

    void refreshWidgetQuote() { refreshQuotes(Collections.singletonList(watchlist().get(0))); }

    private void saveQuotes(Map<String, Quote> quotes) throws JSONException {
        synchronized (CACHE_LOCK) {
            JSONObject store = readObject(preferences.getString(QUOTES_KEY, "{}"));
            JSONObject bounded = new JSONObject();
            for (String id : watchlist()) {
                Quote quote = quotes.get(id);
                JSONObject original = store.optJSONObject(id);
                if (quote != null && (original == null || original.optLong("receivedAt") <= quote.receivedAt)) {
                    JSONObject entry = new JSONObject().put("price", quote.price).put("receivedAt", quote.receivedAt);
                    if (quote.change != null) entry.put("change", quote.change);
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
        HttpURLConnection connection = (HttpURLConnection) new URL("https://api.hyperliquid.xyz/info").openConnection();
        try {
            connection.setConnectTimeout(3_000);
            connection.setReadTimeout(4_000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setInstanceFollowRedirects(false);
            connection.setDoOutput(true);
            byte[] request = message.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(request.length);
            try (OutputStream body = connection.getOutputStream()) { body.write(request); }
            if (connection.getResponseCode() != 200) throw new IOException("Hyperliquid " + connection.getResponseCode());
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
