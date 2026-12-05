package com.cooper.nosceisland;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FloatingCardService extends Service {
    private static final String CHANNEL = "floating-card";
    private static final String STOP = "com.cooper.nosceisland.STOP_FLOATING_CARD";
    private static final int NOTIFICATION = 42;
    private static final int RAIL_WIDTH = 60;
    private static final int RAIL_ROW_HEIGHT = 52;
    private static final int RAIL_PADDING = 3;
    private static final int CAPSULE_HEIGHT = 40;
    private static final int CAPSULE_WIDTH = 198;
    private static final long ROTATION_DELAY = 6_000;
    private static final int ISLAND_SURFACE = 0xff0b1812;
    private static final int SETTINGS_MARGIN = 6;
    private static final int PALE = 0xffc6dad0;
    private static final int INK = 0xfff0fff6;
    private static final int SURFACE = 0xff17382e;
    private static volatile boolean running;
    private static FloatingCardService activeService;
    private static Runnable visibilityChanged;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable quotePoll = this::poll;
    private final Runnable capsuleRotation = this::rotateCapsule;
    private final Rect camera = new Rect();
    private int statusBarHeight;
    private int screenWidth, screenHeight;
    private int islandAnchorX, islandAnchorY;

    private WindowManager manager;
    private WindowManager.LayoutParams params;
    private LinearLayout card;
    private final List<QuoteRow> rows = new ArrayList<>();
    private final Map<String, OverlayPriceMovement> movements = new HashMap<>();
    private DisplayOptions.OverlayStyle style;
    private MarketData data;
    private SharedPreferences options;
    private List<String> watchlist;
    private String capsuleAsset;
    private boolean touchingCapsule;
    private boolean polling;
    private boolean closed;

    private final SharedPreferences.OnSharedPreferenceChangeListener displayChanged = (preferences, key) -> {
        if (DisplayOptions.OPACITY.equals(key)) syncWindow();
        if (DisplayOptions.RED_UP.equals(key)) render();
        if (DisplayOptions.OVERLAY_STYLE.equals(key) && card != null && style != requestedStyle()) showCard();
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener marketChanged = (preferences, key) -> {
        if (MarketData.WATCHLIST_KEY.equals(key)) updateWatchlist();
        if (MarketData.QUOTES_KEY.equals(key)) render();
    };

    static boolean isRunning() { return running; }

    static boolean restoreFromActivity(Context context) {
        return DisplayOptions.overlayEnabled(context) && startFromActivity(context);
    }

    static boolean startFromActivity(Context context) {
        if (!Settings.canDrawOverlays(context)) return false;
        if (running) return true;
        try {
            context.startForegroundService(new Intent(context, FloatingCardService.class));
            return true;
        } catch (IllegalStateException | SecurityException error) {
            return false;
        }
    }

    static void disable(Context context) {
        DisplayOptions.setOverlayEnabled(context, false);
        context.stopService(new Intent(context, FloatingCardService.class));
    }

    static void setVisibilityListener(Runnable listener) {
        visibilityChanged = listener;
    }

    @Override public void onCreate() {
        super.onCreate();
        activeService = this;
        manager = getSystemService(WindowManager.class);
        data = new MarketData(this);
        watchlist = data.watchlist();
        data.observe(marketChanged);
        options = DisplayOptions.settings(this);
        options.registerOnSharedPreferenceChangeListener(displayChanged);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            DisplayOptions.setOverlayEnabled(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!DisplayOptions.overlayEnabled(this) || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            Notification notification = notification();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION, notification);
            }
            if (card == null) {
                showCard();
                if (card != null) refreshSoon();
            }
        } catch (SecurityException | WindowManager.BadTokenException error) {
            stopSelf();
        }
        return card != null ? START_STICKY : START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "悬浮卡片",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 1,
                MainActivity.settingsIntent(this),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent close = PendingIntent.getService(this, 2,
                new Intent(this, FloatingCardService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.island_mark)
                .setContentTitle("Nosce Island 悬浮卡片")
                .setContentText("显示自选行情的标记价")
                .setContentIntent(open).addAction(R.drawable.island_mark, "关闭悬浮卡片", close)
                .setOngoing(true).setOnlyAlertOnce(true).build();
    }

    private DisplayOptions.OverlayStyle requestedStyle() {
        return DisplayOptions.overlayStyle(this);
    }

    private void showCard() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        removeCard();
        style = requestedStyle();
        boolean capsule = isCapsule();
        LinearLayout surface = new LinearLayout(this);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setGravity(Gravity.CENTER);
        int inset = capsule ? 0 : dp(RAIL_PADDING);
        surface.setPadding(inset, inset, inset, inset);
        surface.setBackground(rounded(capsule ? ISLAND_SURFACE : SURFACE, capsule ? 24 : 8));
        fillRows(surface);
        readDisplay();

        params = new WindowManager.LayoutParams(overlayWidth(), overlayHeight(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.setTitle("Nosce Island · " + style.label);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        if (capsule) {
            params.flags |= WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            if (Build.VERSION.SDK_INT >= 30) {
                params.setFitInsetsTypes(0);
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else if (Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        }
        placeCard();
        layoutIslandLabels();
        try {
            manager.addView(surface, params);
            card = surface;
            running = true;
            if (visibilityChanged != null) visibilityChanged.run();
            render();
            scheduleRotation();
        } catch (SecurityException | WindowManager.BadTokenException error) {
            stopSelf();
        }
    }

    private void fillRows(LinearLayout surface) {
        rows.clear();
        surface.removeAllViews();
        if (isCapsule()) {
            if (!watchlist.contains(capsuleAsset)) capsuleAsset = watchlist.get(0);
            QuoteRow row = new QuoteRow(capsuleAsset);
            row.islandContent = new FrameLayout(this);
            row.islandFigures = new LinearLayout(this);
            row.islandFigures.setOrientation(LinearLayout.VERTICAL);
            row.islandFigures.setGravity(Gravity.CENTER);
            row.islandFigures.addView(row.amount, new LinearLayout.LayoutParams(-1, dp(17)));
            row.islandFigures.addView(row.change, new LinearLayout.LayoutParams(-1, dp(12)));
            row.islandContent.addView(row.title, new FrameLayout.LayoutParams(-1, -1));
            row.islandContent.addView(row.islandFigures, new FrameLayout.LayoutParams(-1, -1));
            row.view.addView(row.islandContent, new LinearLayout.LayoutParams(-1, -1));
            surface.addView(row.view, new LinearLayout.LayoutParams(-1, -1));
            rows.add(row);
            return;
        }
        for (String id : watchlist) {
            if (!rows.isEmpty()) {
                View divider = new View(this);
                divider.setBackgroundColor(0x35c5e4d5);
                surface.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
            }
            QuoteRow row = new QuoteRow(id);
            row.view.setOrientation(LinearLayout.VERTICAL);
            row.view.addView(row.amount, new LinearLayout.LayoutParams(-1, dp(18)));
            row.view.addView(row.change, new LinearLayout.LayoutParams(-1, dp(15)));
            row.view.addView(row.title, new LinearLayout.LayoutParams(-1, dp(13)));
            surface.addView(row.view, new LinearLayout.LayoutParams(-1, dp(RAIL_ROW_HEIGHT)));
            rows.add(row);
        }
    }

    private final class QuoteRow {
        String id;
        final LinearLayout view;
        final TextView title, amount, change;
        FrameLayout islandContent;
        LinearLayout islandFigures;

        QuoteRow(String id) {
            boolean capsule = isCapsule();
            view = new LinearLayout(FloatingCardService.this);
            view.setGravity(Gravity.CENTER);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            view.setOnClickListener(item -> openTrend(this.id));
            view.setOnTouchListener(new OverlayDrag());
            title = text(capsule ? 12 : 10, PALE, true);
            amount = text(capsule ? 14 : 13, INK, true);
            change = text(11, PALE, false);
            bindAsset(id);
        }

        void bindAsset(String assetId) {
            id = assetId;
            String symbol = new MarketData.Asset(id).symbol;
            for (String other : watchlist) {
                if (!id.equals(other) && symbol.equals(new MarketData.Asset(other).symbol)) {
                    symbol = id;
                    break;
                }
            }
            title.setText(symbol);
        }
    }

    private void scheduleRotation() {
        handler.removeCallbacks(capsuleRotation);
        if (card != null && isCapsule() && watchlist.size() > 1 && !touchingCapsule) {
            handler.postDelayed(capsuleRotation, ROTATION_DELAY);
        }
    }

    private void rotateCapsule() {
        if (card == null || !isCapsule() || touchingCapsule || watchlist.size() <= 1) return;
        int index = watchlist.indexOf(capsuleAsset);
        capsuleAsset = watchlist.get((index + 1) % watchlist.size());
        rows.get(0).bindAsset(capsuleAsset);
        render();
        scheduleRotation();
    }

    private boolean isCapsule() { return style == DisplayOptions.OverlayStyle.CAPSULE; }

    private void openTrend(String id) {
        try {
            startActivity(TrendActivity.intent(this, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (SecurityException ignored) {
            // Some devices restrict activity launches from overlays.
        }
    }

    private final class OverlayDrag implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(FloatingCardService.this).getScaledTouchSlop();
        private float startX, startY;
        private int originalX, originalY;
        private boolean moved;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (isCapsule()) {
                        touchingCapsule = true;
                        handler.removeCallbacks(capsuleRotation);
                    }
                    startX = event.getRawX();
                    startY = event.getRawY();
                    originalX = params.x;
                    originalY = params.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = Math.round(event.getRawX() - startX);
                    int dy = Math.round(event.getRawY() - startY);
                    moved |= Math.abs(dx) > slop || Math.abs(dy) > slop;
                    if (moved && !options.getBoolean(DisplayOptions.LOCKED, false)) {
                        params.x = originalX + dx;
                        params.y = originalY + dy;
                        syncWindow();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) view.performClick();
                    else if (!options.getBoolean(DisplayOptions.LOCKED, false)) savePosition();
                    endTouch();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (moved && !options.getBoolean(DisplayOptions.LOCKED, false)) savePosition();
                    endTouch();
                    return true;
                default:
                    return false;
            }
        }

        private void endTouch() {
            if (!isCapsule()) return;
            touchingCapsule = false;
            scheduleRotation();
        }

        private void savePosition() {
            if (isCapsule()) {
                options.edit().putInt(DisplayOptions.ISLAND_OFFSET_X, params.x - islandAnchorX)
                        .putInt(DisplayOptions.ISLAND_OFFSET_Y, params.y - islandAnchorY).apply();
            } else {
                options.edit().putInt(DisplayOptions.RAIL_X, params.x)
                        .putInt(DisplayOptions.RAIL_Y, params.y).apply();
            }
        }
    }

    private void render() {
        if (card == null) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
        for (Map.Entry<String, MarketData.Quote> entry : quotes.entrySet()) {
            MarketData.Quote quote = entry.getValue();
            movements.computeIfAbsent(entry.getKey(), id -> new OverlayPriceMovement())
                    .update(quote.price, quote.receivedAt);
        }
        for (QuoteRow row : rows) {
            MarketData.Quote quote = quotes.get(row.id);
            row.amount.setText(quote == null ? "—" : quote.amountLabel());
            String delta = quote == null ? "—" : quote.percentageLabel();
            row.change.setText(delta);
            boolean stale = quote != null && quote.stale();
            Double amountChange = quote == null ? null : quote.change;
            OverlayPriceMovement movement = movements.get(row.id);
            if (movement != null && movement.direction() != 0) amountChange = (double) movement.direction();
            row.amount.setTextColor(stale ? PALE : DisplayOptions.changeColor(this, amountChange, true, INK));
            row.change.setTextColor(stale ? PALE : DisplayOptions.quoteColor(this, quote, true, INK));
            String price = quote == null ? "—" : quote.priceLabel(row.id);
            row.view.setContentDescription(row.id + "，" + price + "，" + delta
                    + (stale ? "，数据暂未更新" : "") + "，查看走势");
        }
    }

    private void updateWatchlist() {
        List<String> current = data.watchlist();
        if (current.equals(watchlist)) return;
        String next = current.get(0);
        for (String asset : current) {
            if (!watchlist.contains(asset)) {
                next = asset;
                break;
            }
        }
        watchlist = current;
        capsuleAsset = next;
        movements.keySet().retainAll(watchlist);
        if (card == null) return;
        if (isCapsule()) {
            rows.get(0).bindAsset(capsuleAsset);
            scheduleRotation();
        } else {
            fillRows(card);
            syncWindow();
        }
        render();
        refreshSoon();
    }

    private void refreshSoon() {
        handler.removeCallbacks(quotePoll);
        if (!polling && card != null) handler.post(quotePoll);
    }

    private void poll() {
        if (closed || polling || card == null) return;
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        List<String> requested = new ArrayList<>(watchlist);
        polling = true;
        worker.execute(() -> {
            data.refreshQuotes(requested);
            handler.post(() -> {
                if (closed) return;
                polling = false;
                if (!requested.equals(watchlist)) {
                    refreshSoon();
                    return;
                }
                render();
                WatchWidget.renderAll(this);
                handler.postDelayed(quotePoll, 8_000);
            });
        });
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        reposition();
    }

    private void reposition() {
        if (card == null) return;
        readDisplay();
        params.width = overlayWidth();
        params.height = overlayHeight();
        placeCard();
        syncWindow();
    }

    private void placeCard() {
        int right = screenWidth - params.width;
        if (isCapsule()) {
            islandAnchorX = camera.isEmpty() ? right / 2
                    : Math.max(0, Math.min(right, camera.centerX() - params.width / 2));
            // The system status bar is above app overlays and gets the touches there.
            // Tuck the capsule immediately below the camera and keep its labels tappable.
            islandAnchorY = Math.max(statusBarHeight, camera.bottom) + dp(2);
            params.x = islandAnchorX + options.getInt(DisplayOptions.ISLAND_OFFSET_X, 0);
            params.y = islandAnchorY + options.getInt(DisplayOptions.ISLAND_OFFSET_Y, 0);
        } else {
            params.x = options.getInt(DisplayOptions.RAIL_X, right - dp(SETTINGS_MARGIN));
            params.y = options.getInt(DisplayOptions.RAIL_Y, dp(84));
        }
        clamp();
    }

    private void syncWindow() {
        if (card == null) return;
        params.alpha = DisplayOptions.opacity(this) / 100f;
        params.height = overlayHeight();
        clamp();
        layoutIslandLabels();
        try {
            manager.updateViewLayout(card, params);
        } catch (SecurityException | IllegalArgumentException error) {
            stopSelf();
        }
    }

    private void clamp() {
        params.x = Math.max(0, Math.min(screenWidth - params.width, params.x));
        params.y = Math.max(0, Math.min(screenHeight - params.height, params.y));
    }

    private void layoutIslandLabels() {
        if (!isCapsule() || rows.isEmpty()) return;
        QuoteRow row = rows.get(0);
        int left = dp(7), right = params.width - left;
        if (Rect.intersects(camera, new Rect(params.x, params.y, params.x + params.width, params.y + params.height))) {
            int before = Math.max(left, camera.left - params.x - dp(6));
            int after = Math.min(right, camera.right - params.x + dp(6));
            if (before - left >= dp(32) && right - after >= dp(52)) {
                position(row.title, left, before);
                position(row.islandFigures, after, right);
                return;
            }
            if (before - left > right - after) right = before;
            else left = after;
        }
        int divider = left + (right - left) * 2 / 5;
        position(row.title, left, divider);
        position(row.islandFigures, divider, right);
    }

    private void position(View view, int left, int right) {
        FrameLayout.LayoutParams layout = (FrameLayout.LayoutParams) view.getLayoutParams();
        int width = Math.max(0, right - left);
        if (layout.leftMargin == left && layout.width == width) return;
        layout.leftMargin = left;
        layout.width = width;
        view.setLayoutParams(layout);
    }

    private void readDisplay() {
        camera.setEmpty();
        int statusResource = getResources().getIdentifier("status_bar_height", "dimen", "android");
        statusBarHeight = statusResource == 0 ? dp(24) : getResources().getDimensionPixelSize(statusResource);
        DisplayCutout cutout = null;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = manager.getCurrentWindowMetrics();
            WindowInsets insets = metrics.getWindowInsets();
            if (isCapsule()) {
                statusBarHeight = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
                screenWidth = metrics.getBounds().width();
                screenHeight = metrics.getBounds().height() - insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
                cutout = insets.getDisplayCutout();
            } else {
                android.graphics.Insets bars = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                screenWidth = metrics.getBounds().width() - bars.left - bars.right;
                screenHeight = metrics.getBounds().height() - bars.top - bars.bottom;
            }
        } else {
            Display display = manager.getDefaultDisplay();
            Point size = new Point();
            if (isCapsule()) {
                display.getRealSize(size);
                if (Build.VERSION.SDK_INT >= 29) cutout = display.getCutout();
            } else {
                display.getSize(size);
            }
            screenWidth = size.x;
            screenHeight = size.y;
        }
        if (Build.VERSION.SDK_INT >= 29 && cutout != null) camera.set(cutout.getBoundingRectTop());
    }

    private int overlayWidth() {
        return Math.max(1, Math.min(dp(isCapsule() ? CAPSULE_WIDTH : RAIL_WIDTH), screenWidth - dp(12)));
    }

    private int overlayHeight() {
        if (isCapsule()) return dp(CAPSULE_HEIGHT);
        return 2 * dp(RAIL_PADDING) + watchlist.size() * dp(RAIL_ROW_HEIGHT)
                + (watchlist.size() - 1) * dp(1);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private TextView text(int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setTextColor(color);
        text.setIncludeFontPadding(false);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(1);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setAutoSizeTextTypeUniformWithConfiguration(8, size, 1, TypedValue.COMPLEX_UNIT_SP);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private void removeCard() {
        handler.removeCallbacks(capsuleRotation);
        touchingCapsule = false;
        if (card != null) {
            manager.removeView(card);
            card = null;
            rows.clear();
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        closed = true;
        running = false;
        activeService = null;
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        data.stopObserving(marketChanged);
        options.unregisterOnSharedPreferenceChangeListener(displayChanged);
        removeCard();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (visibilityChanged != null) visibilityChanged.run();
        super.onDestroy();
    }
}
