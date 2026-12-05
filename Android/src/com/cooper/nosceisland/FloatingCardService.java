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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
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
    private static final int CAPSULE_HEIGHT = 44;
    private static final int SETTINGS_MARGIN = 6;
    private static final int PALE = 0xffc6dad0;
    private static final int INK = 0xfff0fff6;
    private static final int SURFACE = 0xff17382e;
    private static volatile boolean running;
    private static FloatingCardService activeService;
    private static boolean appVisible;
    private static Runnable visibilityChanged;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable quotePoll = this::poll;

    private WindowManager manager;
    private WindowManager.LayoutParams params;
    private LinearLayout card;
    private final List<QuoteRow> rows = new ArrayList<>();
    private DisplayOptions.OverlayStyle style;
    private MarketData data;
    private SharedPreferences options;
    private List<String> watchlist;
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

    static int appTopClearance() {
        return activeService != null && activeService.card != null && activeService.isCapsule()
                ? CAPSULE_HEIGHT + 2 * SETTINGS_MARGIN : 0;
    }

    static int appSideClearance() {
        return activeService != null && activeService.card != null && !activeService.isCapsule()
                ? RAIL_WIDTH + SETTINGS_MARGIN : 0;
    }

    static void appVisible(boolean visible, Runnable listener) {
        visibilityChanged = listener;
        if (appVisible == visible) return;
        appVisible = visible;
        if (activeService != null && activeService.card != null) activeService.reposition();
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
                new Intent(this, SettingsActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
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
        return DisplayOptions.overlayStyle(this, watchlist.size());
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
        surface.setPadding(dp(capsule ? 9 : RAIL_PADDING), dp(capsule ? 0 : RAIL_PADDING),
                dp(capsule ? 9 : RAIL_PADDING), dp(capsule ? 0 : RAIL_PADDING));
        surface.setBackground(rounded(SURFACE, capsule ? 22 : 8));
        fillRows(surface);

        params = new WindowManager.LayoutParams(overlayWidth(), overlayHeight(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.setTitle("Nosce Island · " + style.label);
        params.gravity = capsule ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.TOP | Gravity.LEFT;
        placeCard();
        try {
            manager.addView(surface, params);
            card = surface;
            running = true;
            if (visibilityChanged != null) visibilityChanged.run();
            render();
        } catch (SecurityException | WindowManager.BadTokenException error) {
            stopSelf();
        }
    }

    private void fillRows(LinearLayout surface) {
        rows.clear();
        surface.removeAllViews();
        if (isCapsule()) {
            QuoteRow row = new QuoteRow(watchlist.get(0));
            row.view.setOrientation(LinearLayout.HORIZONTAL);
            addSegment(row.view, row.title, 21);
            addSegment(row.view, row.amount, 48);
            addSegment(row.view, row.change, 31);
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
            row.view.setOnTouchListener(new RailDrag());
            surface.addView(row.view, new LinearLayout.LayoutParams(-1, dp(RAIL_ROW_HEIGHT)));
            rows.add(row);
        }
    }

    private final class QuoteRow {
        final String id;
        final LinearLayout view;
        final TextView title, amount, change;

        QuoteRow(String id) {
            this.id = id;
            MarketData.Asset asset = new MarketData.Asset(id);
            boolean capsule = isCapsule();
            String symbol = asset.symbol;
            for (String other : watchlist) {
                if (!id.equals(other) && symbol.equals(new MarketData.Asset(other).symbol)) {
                    symbol = id;
                    break;
                }
            }
            view = new LinearLayout(FloatingCardService.this);
            view.setGravity(Gravity.CENTER);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            view.setOnClickListener(item -> openTrend(id));
            title = text(capsule ? 11 : 10, PALE, true);
            amount = text(capsule ? 14 : 13, INK, true);
            change = text(capsule ? 12 : 11, PALE, false);
            title.setText(symbol);
        }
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

    private final class RailDrag implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(FloatingCardService.this).getScaledTouchSlop();
        private float startX, startY;
        private int originalX, originalY;
        private boolean moved;

        @Override public boolean onTouch(View view, MotionEvent event) {
            if (appVisible || options.getBoolean(DisplayOptions.LOCKED, false)) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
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
                    if (moved) {
                        params.x = originalX + dx;
                        params.y = originalY + dy;
                        syncWindow();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) return view.performClick();
                    savePosition();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (moved) savePosition();
                    return true;
                default:
                    return false;
            }
        }

        private void savePosition() {
            options.edit().putInt(DisplayOptions.RAIL_X, params.x)
                    .putInt(DisplayOptions.RAIL_Y, params.y).apply();
        }
    }

    private void render() {
        if (card == null) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
        for (QuoteRow row : rows) {
            MarketData.Quote quote = quotes.get(row.id);
            row.amount.setText(quote == null ? "—" : quote.amountLabel());
            String delta = quote == null ? "—" : quote.percentageLabel();
            row.change.setText(delta);
            boolean stale = quote != null && quote.stale();
            int color = stale ? PALE : DisplayOptions.quoteColor(this, quote, true, INK);
            row.amount.setTextColor(color);
            row.change.setTextColor(color);
            String price = quote == null ? "—" : quote.priceLabel(row.id);
            row.view.setContentDescription(row.id + "，" + price + "，" + delta
                    + (stale ? "，数据暂未更新" : "") + "，查看走势");
        }
    }

    private void updateWatchlist() {
        List<String> current = data.watchlist();
        if (current.equals(watchlist)) return;
        watchlist = current;
        if (card == null) return;
        if (style != requestedStyle()) {
            showCard();
        } else {
            fillRows(card);
            syncWindow();
            render();
        }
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
        params.width = overlayWidth();
        placeCard();
        syncWindow();
    }

    private void placeCard() {
        if (isCapsule()) {
            params.x = 0;
            params.y = dp(SETTINGS_MARGIN);
        } else {
            int right = screenSize()[0] - params.width - dp(SETTINGS_MARGIN);
            params.x = appVisible ? right : options.getInt(DisplayOptions.RAIL_X, right);
            params.y = appVisible ? dp(SETTINGS_MARGIN) : options.getInt(DisplayOptions.RAIL_Y, dp(84));
            clamp(params, params.height);
        }
    }

    private void syncWindow() {
        if (card == null) return;
        params.alpha = DisplayOptions.opacity(this) / 100f;
        params.width = overlayWidth();
        params.height = overlayHeight();
        if (!isCapsule()) clamp(params, params.height);
        try {
            manager.updateViewLayout(card, params);
        } catch (SecurityException | IllegalArgumentException error) {
            stopSelf();
        }
    }

    private void clamp(WindowManager.LayoutParams position, int height) {
        int[] size = screenSize();
        position.x = Math.max(0, Math.min(size[0] - position.width, position.x));
        position.y = Math.max(0, Math.min(size[1] - height, position.y));
    }

    private int[] screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = manager.getCurrentWindowMetrics();
            android.graphics.Insets bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            return new int[]{metrics.getBounds().width() - bars.left - bars.right,
                    metrics.getBounds().height() - bars.top - bars.bottom};
        }
        android.graphics.Point size = new android.graphics.Point();
        manager.getDefaultDisplay().getSize(size);
        return new int[]{size.x, size.y};
    }

    private int overlayWidth() {
        return Math.max(1, Math.min(dp(isCapsule() ? 214 : RAIL_WIDTH), screenSize()[0] - dp(12)));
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

    private void addSegment(LinearLayout row, TextView child, int weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(28), weight);
        params.setMarginEnd(dp(2));
        row.addView(child, params);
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
