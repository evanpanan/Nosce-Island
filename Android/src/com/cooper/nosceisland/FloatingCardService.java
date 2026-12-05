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

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FloatingCardService extends Service {
    private static final String CHANNEL = "floating-card";
    private static final String STOP = "com.cooper.nosceisland.STOP_FLOATING_CARD";
    private static final int NOTIFICATION = 42;
    private static final int RAIL_HEIGHT = 84;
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
    private TextView title, amount, change, stamp;
    private GradientDrawable statusDot;
    private DisplayOptions.OverlayStyle style;
    private MarketData data;
    private SharedPreferences options;
    private Set<String> updated = Collections.emptySet();
    private List<String> watchlist;
    private String shownAsset;
    private boolean polling;
    private boolean requested;
    private boolean closed;

    private final SharedPreferences.OnSharedPreferenceChangeListener displayChanged = (preferences, key) -> {
        if (DisplayOptions.OPACITY.equals(key)) syncWindow();
        if (DisplayOptions.RED_UP.equals(key)) render();
        if (DisplayOptions.OVERLAY_STYLE.equals(key) && card != null) showCard();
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

    static int appClearance(DisplayOptions.OverlayStyle style) {
        return (style == DisplayOptions.OverlayStyle.CAPSULE ? CAPSULE_HEIGHT : RAIL_HEIGHT) + 2 * SETTINGS_MARGIN;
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
        shownAsset = watchlist.get(0);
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

    private void showCard() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        removeCard();
        style = DisplayOptions.overlayStyle(this);
        boolean pill = isCapsule();
        LinearLayout surface = new LinearLayout(this);
        surface.setOrientation(pill ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        surface.setGravity(Gravity.CENTER);
        surface.setPadding(dp(pill ? 10 : 7), dp(pill ? 0 : 7), dp(pill ? 10 : 7), dp(pill ? 0 : 7));
        surface.setBackground(rounded(SURFACE, pill ? 24 : 12));
        surface.setOnClickListener(view -> openTrend());
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

        title = text(11, PALE, true);
        amount = text(pill ? 14 : 16, INK, true);
        change = text(pill ? 11 : 12, PALE, false);
        stamp = null;
        statusDot = null;

        if (pill) {
            View dot = new View(this);
            statusDot = rounded(PALE, 4);
            dot.setBackground(statusDot);
            LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(6), dp(6));
            mark.setMarginEnd(dp(5));
            surface.addView(dot, mark);
            addSegment(surface, title, 18);
            addSegment(surface, amount, 44);
            addSegment(surface, change, 38);
        } else {
            surface.addView(title, new LinearLayout.LayoutParams(-1, dp(15)));
            surface.addView(amount, new LinearLayout.LayoutParams(-1, dp(23)));
            surface.addView(change, new LinearLayout.LayoutParams(-1, dp(17)));
            stamp = text(10, PALE, false);
            surface.addView(stamp, new LinearLayout.LayoutParams(-1, dp(15)));
            surface.setOnTouchListener(new RailDrag());
        }

        params = new WindowManager.LayoutParams(overlayWidth(), pill ? dp(CAPSULE_HEIGHT) : -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.setTitle("Nosce Island · " + style.label);
        params.gravity = pill ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.TOP | Gravity.LEFT;
        params.alpha = DisplayOptions.opacity(this) / 100f;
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

    private boolean isCapsule() { return style == DisplayOptions.OverlayStyle.CAPSULE; }

    private void openTrend() {
        try {
            startActivity(TrendActivity.intent(this, shownAsset)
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
        String id = shownAsset;
        MarketData.Quote quote = data.cachedQuotes(Collections.singleton(id)).get(id);
        title.setText(id);
        String price = quote == null ? "—" : quote.priceLabel(id);
        String delta = quote == null || quote.change == null ? "—" : quote.changeLabel();
        amount.setText(price);

        boolean stale = quote != null && quote.stale();
        boolean fresh = quote != null && !stale && (!requested || updated.contains(id));
        String health = stale ? "数据暂未更新" : fresh ? "已更新" : requested ? "正在重连" : "正在连接";
        String received = quote == null ? "" : quote.timeLabel();
        change.setText(fresh || !isCapsule() ? delta : health);
        int color = fresh ? DisplayOptions.quoteColor(this, quote, true, INK) : PALE;
        amount.setTextColor(color);
        change.setTextColor(color);
        if (stamp != null) {
            stamp.setText(fresh ? health + " · " + received : health);
        }
        if (statusDot != null) {
            statusDot.setColor(fresh ? 0xff9de4be : stale ? 0xffedbc87 : PALE);
        }
        card.setContentDescription(style.label + "，" + id + "，" + price + "，" + delta
                + "，" + health + (received.isEmpty() ? "" : "，收到 " + received) + "，查看走势");
    }

    private void updateWatchlist() {
        List<String> current = data.watchlist();
        if (current.equals(watchlist)) return;
        String next = current.get(0);
        for (String id : current) {
            if (!watchlist.contains(id)) {
                next = id;
                break;
            }
        }
        watchlist = current;
        if (next.equals(shownAsset)) return;
        shownAsset = next;
        updated = Collections.emptySet();
        requested = false;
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
        String id = shownAsset;
        polling = true;
        worker.execute(() -> {
            Set<String> result = data.refreshQuotes(Collections.singletonList(id));
            handler.post(() -> {
                if (closed) return;
                polling = false;
                if (!id.equals(shownAsset)) {
                    refreshSoon();
                    return;
                }
                updated = result;
                requested = true;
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
            clamp(params, dp(RAIL_HEIGHT));
        }
    }

    private void syncWindow() {
        if (card == null) return;
        params.alpha = DisplayOptions.opacity(this) / 100f;
        params.width = overlayWidth();
        if (!isCapsule()) clamp(params, Math.max(dp(RAIL_HEIGHT), card.getHeight()));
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
        return Math.max(1, Math.min(dp(isCapsule() ? 214 : 104), screenSize()[0] - dp(12)));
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
