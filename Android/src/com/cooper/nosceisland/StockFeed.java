package com.cooper.nosceisland;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Installation-scoped cash equities. Never substitute a perpetual or use the device clock as a trade time. */
final class StockFeed {
    private final BenefitClient client;
    StockFeed(BenefitClient client) { this.client = client; }

    // SEC metadata is independent of installation registration and quote availability.
    static Map<String, String> directory(android.content.Context context) {
        Map<String, String> names = new LinkedHashMap<>();
        java.util.zip.Inflater inflater = new java.util.zip.Inflater(true);
        try (java.io.InputStream input = context.getResources().openRawResource(R.raw.us_listings);
             java.util.zip.InflaterInputStream stream = new java.util.zip.InflaterInputStream(input, inflater);
             java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                     stream, java.nio.charset.StandardCharsets.UTF_8))) {
            String row;
            while ((row = reader.readLine()) != null) {
                String[] fields = row.split("\t", 3);
                if (fields.length == 3 && ("NASDAQ".equals(fields[1]) || "NYSE".equals(fields[1])))
                    names.put("stock:" + fields[1] + ":" + fields[0], fields[2]);
            }
        } catch (IOException ignored) {
            names.clear();
        } finally {
            inflater.end();
        }
        return names;
    }

    static boolean isStock(String id) { return id != null && id.startsWith("stock:"); }
    static boolean isHK(String id) { return id.startsWith("stock:HKEX:"); }
    static String exchange(String id) {
        int last = id.lastIndexOf(':');
        return last > 6 ? id.substring(6, last) : "";
    }

    List<MarketData.Asset> catalog() throws IOException, JSONException {
        List<MarketData.Asset> result = new ArrayList<>();
        int offset = 0;
        while (true) {
            JSONObject page = client.call("/v1/catalog?stock_ids=true&limit=2000&offset=" + offset, "GET", null);
            JSONArray ids = page.getJSONArray("stockIds");
            for (int i = 0; i < ids.length(); i++) {
                String id = ids.getString(i);
                if (id.matches("stock:(HKEX|NASDAQ|NYSE|AMEX|ARCA|NYSEARCA|BATS):[A-Za-z0-9.\\-]{1,64}"))
                    result.add(new MarketData.Asset(id));
            }
            if (page.isNull("nextOffset")) return result;
            int next = page.getInt("nextOffset");
            if (next <= offset || next > 100_000) throw new IOException("Invalid stock page");
            offset = next;
        }
    }

    Map<String, MarketData.Quote> quotes(List<String> ids) throws IOException, JSONException {
        JSONObject frame = client.call("/v1/quotes", "POST", new JSONObject().put("symbols", new JSONArray(ids)));
        JSONArray rows = frame.getJSONArray("quotes");
        Map<String, MarketData.Quote> result = new LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !ids.contains(row.optString("id"))) continue;
            MarketData.Quote quote = parse(row, System.currentTimeMillis());
            if (quote != null) result.put(row.optString("id"), quote);
        }
        return result;
    }

    static MarketData.Quote parse(JSONObject row, long now) {
        String id = row.optString("id"), source = row.optString("source");
        if (!isStock(id) || id.lastIndexOf(':') <= 6 || !"last".equals(row.optString("basis"))
                || !id.substring(id.lastIndexOf(':') + 1).equals(row.optString("symbol"))
                || !(isHK(id) ? "HKD" : "USD").equals(row.optString("currency"))) return null;
        int delay = row.optInt("delaySeconds", -1);
        if (delay < 0 || delay > 86_400 || !(source.equals("Twelve Data · " + exchange(id))
                || (delay == 0 && source.equals("Longbridge · " + exchange(id))
                    && (isHK(id) || "NASDAQ".equals(exchange(id)) || "NYSE".equals(exchange(id))))
                || ("Alpaca · IEX".equals(source) && !isHK(id) && delay == 0))) return null;
        try {
            long time = Instant.parse(row.optString("updatedAt")).toEpochMilli();
            long received = Instant.parse(row.optString("receivedAt")).toEpochMilli();
            double price = row.optDouble("price"), change = row.optDouble("change");
            if (time <= 0 || time > received + 5000 || received > now + 5000 || received <= 0
                    || !Double.isFinite(price) || price <= 0) return null;
            return new MarketData.Quote(price, Double.isFinite(change) ? change : null, null,
                    received, time, delay, "closed".equals(row.optString("marketState")), source);
        } catch (DateTimeParseException | ArithmeticException error) { return null; }
    }
}
