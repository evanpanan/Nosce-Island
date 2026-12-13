package com.cooper.nosceisland;

import android.content.Context;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

/** Device-local, read-only client for Alpaca's IEX market data. */
final class PersonalEquities {
    static final String SOURCE = "Alpaca · IEX";
    private static final String ALIAS = "island.personal.iex";
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final long DAY = 86_400_000L;

    static boolean enabled(Context context) {
        return DisplayOptions.settings(context).contains(ALIAS);
    }

    static boolean supports(Context context, String id) {
        return YahooEquities.isUS(id) && enabled(context);
    }

    static void disconnect(Context context) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        store.deleteEntry(ALIAS);
        DisplayOptions.settings(context).edit().remove(ALIAS).apply();
    }

    static void connect(Context context, String key, String secret) throws Exception {
        if (!key.matches("[!-~]{1,256}") || !secret.matches("[!-~]{1,256}")) throw new IOException();
        String[] keys = {key, secret};
        if (bars("AAPL", MarketData.TrendRange.DAY, keys).isEmpty()) throw new IOException();
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey());
        byte[] encrypted = cipher.doFinal((key + "\n" + secret).getBytes(StandardCharsets.UTF_8));
        String blob = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        DisplayOptions.settings(context).edit().putString(ALIAS, blob).apply();
    }

    private static String[] credentials(Context context) throws IOException {
        try {
            String[] blob = DisplayOptions.settings(context).getString(ALIAS, "").split("\\.");
            if (blob.length != 2) throw new IOException();
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, (SecretKey) store.getKey(ALIAS, null),
                    new GCMParameterSpec(128, Base64.decode(blob[0], Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(blob[1], Base64.NO_WRAP)),
                    StandardCharsets.UTF_8).split("\n");
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("Device key unavailable");
        }
    }

    private static JSONObject get(String path, String[] keys) throws IOException, JSONException {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(
                "https://data.alpaca.markets/v2/stocks/" + path + "&feed=iex").openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(14000);
        conn.setRequestProperty("APCA-API-KEY-ID", keys[0]);
        conn.setRequestProperty("APCA-API-SECRET-KEY", keys[1]);
        try {
            if (conn.getResponseCode() != 200) throw new IOException("Data unavailable");
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder json = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) json.append(line);
                return new JSONObject(json.toString());
            }
        } finally { conn.disconnect(); }
    }

    private static String symbol(String id) {
        if (!YahooEquities.isUS(id)) throw new IllegalArgumentException();
        return id.substring(id.lastIndexOf(':') + 1).replace('-', '.');
    }

    static Map<String, MarketData.Quote> snapshots(Context context, List<String> ids) throws IOException, JSONException {
        List<String> tickers = new ArrayList<>();
        for (String id : ids) tickers.add(symbol(id));
        JSONObject rows = get("snapshots?symbols=" + Uri.encode(String.join(",", tickers)), credentials(context));
        Map<String, MarketData.Quote> result = new LinkedHashMap<>();
        ZonedDateTime now = ZonedDateTime.now(NY);
        long received = now.toInstant().toEpochMilli();
        int minute = now.getHour() * 60 + now.getMinute();
        boolean closed = now.getDayOfWeek().getValue() > 5 || minute < 570 || minute >= 960;
        for (String id : ids) {
            JSONObject row = rows.optJSONObject(symbol(id));
            JSONObject trade = row == null ? null : row.optJSONObject("latestTrade");
            if (trade == null || !"V".equals(trade.optString("x"))) continue;
            try {
                Instant time = Instant.parse(trade.optString("t"));
                double price = trade.optDouble("p");
                if (time.toEpochMilli() <= 0 || time.toEpochMilli() > received + 5000 ||
                        !Double.isFinite(price) || price <= 0) continue;
                JSONObject previous = row.optJSONObject("prevDailyBar");
                Double change = null;
                if (previous != null && previous.optDouble("c") > 0 &&
                        Instant.parse(previous.optString("t")).atZone(NY).toLocalDate().isBefore(time.atZone(NY).toLocalDate())) {
                    change = (price / previous.optDouble("c") - 1) * 100;
                }
                result.put(id, new MarketData.Quote(price, change, null, received, time.toEpochMilli(), 0, closed, SOURCE));
            } catch (DateTimeParseException | ArithmeticException ignored) { }
        }
        return result;
    }

    static List<MarketData.TrendPoint> history(Context context, String id, MarketData.TrendRange range)
            throws IOException, JSONException {
        return bars(symbol(id), range, credentials(context));
    }

    private static List<MarketData.TrendPoint> bars(String symbol, MarketData.TrendRange range, String[] keys)
            throws IOException, JSONException {
        String frame;
        switch (range) {
            case QUARTER_HOUR: frame = "15Min"; break;
            case HOUR: frame = "1Hour"; break;
            case FOUR_HOURS: frame = "4Hour"; break;
            case DAY: frame = "1Day"; break;
            case WEEK: frame = "1Week"; break;
            default: throw new IllegalArgumentException();
        }
        long lookback = range == MarketData.TrendRange.FOUR_HOURS ? 730 * DAY : Math.max(range.window * 5, 14 * DAY);
        long start = System.currentTimeMillis() - lookback;
        JSONObject response = get("bars?symbols=" + Uri.encode(symbol) + "&timeframe=" + frame
                + "&limit=" + range.stockLimit() + "&sort=desc&adjustment=raw&start=" + Uri.encode(Instant.ofEpochMilli(start).toString()), keys);
        JSONObject all = response.optJSONObject("bars");
        return parseBars(all == null ? null : all.optJSONArray(symbol), range, System.currentTimeMillis());
    }

    static List<MarketData.TrendPoint> parseBars(JSONArray bars, MarketData.TrendRange range, long now) {
        if (bars == null) return Collections.emptyList();
        TreeMap<Long, MarketData.TrendPoint> points = new TreeMap<>();
        for (int i = 0; i < bars.length(); i++) {
            JSONObject bar = bars.optJSONObject(i);
            if (bar == null) continue;
            try {
                Instant start = Instant.parse(bar.optString("t"));
                if (start.toEpochMilli() <= 0 || start.toEpochMilli() > now) continue;
                long end = start.toEpochMilli() + range.duration;
                if (range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK) {
                    end = start.atZone(NY).toLocalDate().plusDays(range == MarketData.TrendRange.DAY ? 0 : 4)
                            .atTime(16, 0).atZone(NY).toInstant().toEpochMilli();
                }
                MarketData.TrendPoint point = new MarketData.TrendPoint(end, bar.optDouble("o"), bar.optDouble("h"),
                        bar.optDouble("l"), bar.optDouble("c"), bar.optDouble("v"));
                if (point.hasCandle() && Double.isFinite(point.close) && point.close > 0 &&
                        Double.isFinite(point.volume) && point.volume >= 0) points.put(end, point);
            } catch (DateTimeParseException | ArithmeticException ignored) { }
        }
        return new ArrayList<>(points.values());
    }
}
