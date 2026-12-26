package com.cooper.nosceisland;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.nio.charset.StandardCharsets;

final class MarketAssetLogos {
    private static boolean loaded;
    private static JSONObject indices;
    private static Bitmap atlas;
    private static int tileSize, columns;
    private static final LruCache<Integer, Bitmap> TILES = new LruCache<>(160);

    private static final LruCache<String, Bitmap> issuers = new LruCache<>(16);
    private static final LruCache<String, Boolean> misses = new LruCache<>(512);
    private static Set<String> files;

    private MarketAssetLogos() { }

    static Bitmap issuer(Context context, String id) {
        Bitmap cached = issuers.get(id);
        if (cached != null || misses.get(id) != null) return cached;
        try {
            if (files == null) files = new HashSet<>(Arrays.asList(context.getAssets().list("")));
            String name = IssuerLogoKey.filename(id);
            if (name == null || !files.contains(name)) {
                misses.put(id, true);
                return null;
            }
            try (InputStream stream = context.getAssets().open(name)) {
                Bitmap mark = BitmapFactory.decodeStream(stream);
                if (mark != null) issuers.put(id, mark);
                return mark;
            }
        } catch (IOException unavailable) {
            return null;
        }
    }

    static Bitmap icon(Context context, String assetId) {
        if (!loaded) loadIndex(context);
        if (indices == null) return null;
        String id = MarketData.isBinance(assetId) || StockFeed.isStock(assetId) ? assetId : "hl:" + assetId;
        if (MarketData.isOKX(assetId)) {
            String base = new MarketData.Asset(assetId).symbol;
            id = indices.has("hl:" + base) ? "hl:" + base : "bn:" + base + "USDT";
        }
        int slot = indices.optInt(id, -1);
        if (slot < 0) return null;
        Bitmap cached = TILES.get(slot);
        if (cached != null) return cached;
        if (atlas == null) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            atlas = BitmapFactory.decodeResource(context.getResources(), R.raw.market_logo_atlas, options);
        }
        if (atlas == null) return null;
        int x = slot % columns * tileSize, y = slot / columns * tileSize;
        if (x > atlas.getWidth() - tileSize || y > atlas.getHeight() - tileSize) return null;
        Bitmap icon = Bitmap.createBitmap(atlas, x, y, tileSize, tileSize);
        TILES.put(slot, icon);
        return icon;
    }

    private static void loadIndex(Context context) {
        loaded = true;
        try (InputStream input = context.getResources().openRawResource(R.raw.market_logo_index);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int size; (size = input.read(buffer)) != -1;) bytes.write(buffer, 0, size);
            JSONObject index = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            tileSize = index.getInt("tileSize");
            columns = index.getInt("columns");
            if (tileSize > 0 && columns > 0) indices = index.getJSONObject("indices");
        } catch (Exception ignored) { }
    }
}
