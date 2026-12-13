package com.cooper.nosceisland;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Server-sorted pages, keyed by exchange group and metric independently of crypto. */
final class StockRankings {
    final Map<String, String> names = new LinkedHashMap<>();
    final MarketData.Rankings metrics;
    final int page;
    final boolean more;
    final boolean hk;
    final MarketData.MarketSort sort;

    StockRankings(JSONObject data, boolean hk, MarketData.MarketSort sort, int page) throws JSONException {
        this.page = page;
        this.hk = hk;
        this.sort = sort;
        JSONArray rows = data.getJSONArray("diff");
        more = rows.length() == 100 && data.optInt("total") > page * 100;
        JSONObject caps = new JSONObject(), turnover = new JSONObject();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            int venue = row.optInt("f13");
            String ticker = row.optString("f12");
            String id;
            if (hk) {
                String normalized = YahooEquities.hkCode(ticker);
                if (venue != 116 || normalized == null || normalized.length() != 4) continue;
                id = "stock:HKEX:" + normalized;
            } else {
                if (venue != 105 && venue != 106) continue;
                id = (venue == 105 ? "stock:NASDAQ:" : "stock:NYSE:") + ticker.replace('.', '-');
                if (!YahooEquities.isUS(id)) continue;
            }
            double cap = row.optDouble("f20"), traded = row.optDouble("f6");
            if (Double.isFinite(cap) && cap > 0) caps.put(id, cap);
            if (Double.isFinite(traded) && traded >= 0) turnover.put(id, traded);
            if ((sort == MarketData.MarketSort.MARKET_CAP ? caps : turnover).has(id)) {
                names.put(id, row.optString("f14", ticker));
            }
        }
        if (names.isEmpty()) throw new JSONException("No usable stock ranking");
        metrics = new MarketData.Rankings(new JSONObject().put("marketCap", caps).put("turnover", turnover));
    }

    static String key(boolean hk, MarketData.MarketSort sort) {
        return "stocks-v1-" + (hk ? "HK-" : "US-") + sort.key;
    }

    static StockRankings read(Context context, boolean hk, MarketData.MarketSort sort, int page, boolean force)
            throws IOException, JSONException {
        SharedPreferences cache = context.getSharedPreferences("market", Context.MODE_PRIVATE);
        String key = key(hk, sort);
        long age = System.currentTimeMillis() - cache.getLong(key + "-time", 0);
        StockRankings prior = null;
        if (page == 1 && age >= 0 && age < 1800000) {
            try {
                prior = new StockRankings(new JSONObject(cache.getString(key, "{}")), hk, sort, page);
                if (!force && age < 300000) return prior;
            } catch (JSONException ignored) { }
        }
        String segment = hk ? "m:116+t:3,m:116+t:4,m:116+t:1,m:116+t:2" : "m:105,m:106";
        String field = sort == MarketData.MarketSort.MARKET_CAP ? "f20" : "f6";
        String url = "https://push2.eastmoney.com/api/qt/clist/get?pn=" + page
                + "&pz=100&po=1&np=1&fltt=2&invt=2&fid=" + field + "&fs=" + segment + "&fields=f12,f13,f14,f6,f20,f2";
        try {
            JSONObject data = new JSONObject(YahooEquities.download(url)).getJSONObject("data");
            StockRankings result = new StockRankings(data, hk, sort, page);
            if (page == 1) cache.edit().putString(key, data.toString()).putLong(key + "-time", System.currentTimeMillis()).apply();
            return result;
        } catch (IOException | JSONException failure) {
            if (prior != null) return prior;
            throw failure;
        }
    }
}
