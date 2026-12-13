package com.cooper.nosceisland;

import android.content.Context;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import javax.net.ssl.HttpsURLConnection;

/** Only visible rows request an image. Share in-flight loads across screens. */
final class StockLogo extends View {
    private static final ExecutorService workers = Executors.newFixedThreadPool(4);
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private static final LruCache<String, Long> failures = new LruCache<>(256);
    private static final Map<String, List<WeakReference<StockLogo>>> waiting = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path circle = new Path();
    private final RectF bounds = new RectF();
    private final String ticker, initials;
    private boolean requested;

    StockLogo(Context context, MarketData.Asset asset) {
        super(context);
        ticker = new YahooEquities(asset.id).ticker;
        initials = StockFeed.isHK(asset.id) ? ticker.split("[.]")[0] : ticker.substring(0, Math.min(2, ticker.length()));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
    }

    @Override protected void onDraw(Canvas canvas) {
        float r = getWidth() / 2f;
        Bitmap bitmap = images.get(ticker);
        paint.setColor(bitmap == null ? 0xff37725d : Color.WHITE);
        canvas.drawCircle(r, r, r, paint);
        if (bitmap == null) {
            paint.setColor(Color.WHITE);
            paint.setTextSize(r * (initials.length() > 2 ? .56f : .76f));
            canvas.drawText(initials, r, r - (paint.ascent() + paint.descent()) / 2, paint);
            if (!requested) request();
            return;
        }
        float scale = r * .76f / Math.max(bitmap.getWidth(), bitmap.getHeight());
        float w = bitmap.getWidth() * scale, h = bitmap.getHeight() * scale;
        bounds.set(r - w, r - h, r + w, r + h);
        circle.rewind();
        circle.addCircle(r, r, r, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(circle);
        canvas.drawBitmap(bitmap, null, bounds, paint);
        canvas.restore();
    }

    private void request() {
        Long failed = failures.get(ticker);
        if (failed != null && SystemClock.elapsedRealtime() - failed < 300000) return;
        requested = true;
        List<WeakReference<StockLogo>> views = waiting.computeIfAbsent(ticker, key -> new ArrayList<>());
        views.add(new WeakReference<>(this));
        if (views.size() == 1) fetch(ticker);
    }

    private static void fetch(String key) {
        workers.execute(() -> {
            Bitmap result = download(key);
            main.post(() -> {
                if (result != null) images.put(key, result);
                else failures.put(key, SystemClock.elapsedRealtime());
                for (WeakReference<StockLogo> ref : waiting.remove(key)) {
                    StockLogo view = ref.get();
                    if (view != null) {
                        view.requested = false;
                        view.invalidate();
                    }
                }
            });
        });
    }

    private static Bitmap download(String ticker) {
        HttpsURLConnection connection = null;
        try {
            URL url = new URL("https://images.financialmodelingprep.com/symbol/" + ticker + ".png");
            connection = (HttpsURLConnection) url.openConnection();
            connection.setReadTimeout(8500);
            connection.setConnectTimeout(8500);
            if (connection.getResponseCode() != 200) return null;
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int n;
                while ((n = stream.read(buffer)) != -1) {
                    if (bytes.size() + n > 200000) return null;
                    bytes.write(buffer, 0, n);
                }
                byte[] data = bytes.toByteArray();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, options);
                if (options.outWidth > 512 || options.outHeight > 512) return null;
                return BitmapFactory.decodeByteArray(data, 0, data.length);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
