package com.cooper.nosceisland;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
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
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FloatingCardService extends Service {
    private static final String CHANNEL = "floating-card";
    private static final String STOP = "com.cooper.nosceisland.STOP_FLOATING_CARD";
    private static final int NOTIFICATION = 42;
    private static final int PALE = 0xffc6dad0;
    private static volatile boolean running;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable quotePoll = this::poll;
    private final SharedPreferences.OnSharedPreferenceChangeListener displayChanged = (preferences, key) -> {
        if (DisplayOptions.OPACITY.equals(key)) syncWindow();
        if (DisplayOptions.RED_UP.equals(key)) render();
    };

    private WindowManager manager;
    private WindowManager.LayoutParams params;
    private LinearLayout card;
    private TextView title, amount, stamp;
    private MarketData data;
    private SharedPreferences options;
    private Set<String> updated = Collections.emptySet();
    private boolean requested;
    private boolean closed;

    static boolean isRunning() { return running; }

    @Override public void onCreate() {
        super.onCreate();
        manager = getSystemService(WindowManager.class);
        data = new MarketData(this);
        options = DisplayOptions.settings(this);
        options.registerOnSharedPreferenceChangeListener(displayChanged);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.canDrawOverlays(this)) {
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
            if (card == null) showCard();
        } catch (SecurityException | WindowManager.BadTokenException error) {
            stopSelf();
        }
        return START_NOT_STICKY;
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
                .setContentText("显示首位自选的标记价")
                .setContentIntent(open).addAction(R.drawable.island_mark, "关闭悬浮卡片", close)
                .setOngoing(true).setOnlyAlertOnce(true).build();
    }

    private void showCard() {
        LinearLayout surface = new LinearLayout(this);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setPadding(dp(12), dp(6), dp(8), dp(11));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff17382e);
        background.setCornerRadius(dp(14));
        surface.setBackground(background);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        title = text("", 13, PALE);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = text("×", 23, PALE);
        close.setGravity(Gravity.CENTER);
        close.setMinWidth(dp(44));
        close.setMinHeight(dp(40));
        close.setContentDescription("关闭悬浮卡片");
        close.setOnClickListener(view -> stopSelf());
        header.addView(close);
        surface.addView(header);
        amount = text("—", 24, 0xfff0fff6);
        amount.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        surface.addView(amount);
        stamp = text("正在连接", 11, PALE);
        surface.addView(stamp);

        params = new WindowManager.LayoutParams(cardWidth(), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.alpha = DisplayOptions.opacity(this) / 100f;
        params.x = Math.max(0, options.getInt(DisplayOptions.CARD_X, screenSize()[0] - params.width - dp(12)));
        params.y = Math.max(0, options.getInt(DisplayOptions.CARD_Y, dp(75)));
        clamp(params, dp(120));
        surface.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private int originalX, originalY;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (options.getBoolean(DisplayOptions.LOCKED, false)) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = event.getRawX();
                        startY = event.getRawY();
                        originalX = params.x;
                        originalY = params.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.x = originalX + Math.round(event.getRawX() - startX);
                        params.y = originalY + Math.round(event.getRawY() - startY);
                        syncWindow();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        options.edit().putInt(DisplayOptions.CARD_X, params.x)
                                .putInt(DisplayOptions.CARD_Y, params.y).apply();
                        return true;
                    default:
                        return false;
                }
            }
        });
        manager.addView(surface, params);
        card = surface;
        running = true;
        render();
        handler.post(quotePoll);
    }

    private void render() {
        if (card == null) return;
        String id = data.watchlist().get(0);
        MarketData.Quote quote = data.cachedQuotes(Collections.singleton(id)).get(id);
        title.setText("NOSCE ISLAND · " + id);
        amount.setText(quote == null ? "—" : quote.priceLabel());
        amount.setTextColor(DisplayOptions.quoteColor(this, quote, true, 0xfff0fff6));
        String health = quote != null && quote.stale() ? "数据暂未更新"
                : updated.contains(id) ? "已更新" : requested ? "正在重试" : "正在连接";
        stamp.setText(quote == null ? health
                : (quote.change == null ? "" : quote.changeLabel() + " · ")
                    + health + "\n收到 " + quote.timeLabel());
    }

    private void poll() {
        if (closed) return;
        if (!Settings.canDrawOverlays(this)) {
            stopSelf();
            return;
        }
        String id = data.watchlist().get(0);
        worker.execute(() -> {
            Set<String> result = data.refreshQuotes(Collections.singletonList(id));
            handler.post(() -> {
                if (closed) return;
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
        syncWindow();
    }

    private void syncWindow() {
        if (card == null) return;
        params.alpha = DisplayOptions.opacity(this) / 100f;
        params.width = cardWidth();
        clamp(params, Math.max(dp(100), card.getHeight()));
        manager.updateViewLayout(card, params);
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

    private int cardWidth() { return Math.max(dp(120), Math.min(dp(235), screenSize()[0] - dp(16))); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        return text;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        closed = true;
        running = false;
        handler.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        options.unregisterOnSharedPreferenceChangeListener(displayChanged);
        if (card != null) {
            manager.removeView(card);
            card = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
