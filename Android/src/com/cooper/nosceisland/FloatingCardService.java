package com.cooper.nosceisland;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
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
    private static final int CAPSULE_HEIGHT = 40;
    private static final int CAPSULE_WIDTH = 184;
    private static final long ROTATION_DELAY = 6_000;
    private static final int ISLAND_SURFACE = 0xff0a161c;
    private static final int SETTINGS_MARGIN = 6;
    private static final int PALE = 0xffc0d7da;
    private static final int INK = 0xfff3fcfc;
    private static final int SURFACE = 0xff102a33;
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

    private WindowManager manager;
    private WindowManager.LayoutParams params;
    private LinearLayout card;
    private final List<QuoteRow> rows = new ArrayList<>();
    private DisplayOptions.OverlayStyle style;
    private MarketData data;
    private BenefitClient benefits;
    private volatile boolean closed;
    private boolean renewing;
    private boolean recoveryPending;
    private int failedChecks;
    private long lastRecovery;
    private long waitingSince;
    private final Runnable renewAccess = () -> checkAccess(failedChecks > 0 && benefits.needsRecovery());
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { recover(); }
    };
    private ConnectivityManager network;
    private final ConnectivityManager.NetworkCallback connected = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network available) {
            handler.post(FloatingCardService.this::recover);
        }
    };

    // Handler delays pause in deep sleep, while the server grant expires in wall time.
    private void recover() {
        if (closed) return;
        refreshSoon();
        if (!benefits.needsRecovery()) {
            updateWatchlist();
            scheduleAccessCheck(0);
            return;
        }
        if (renewing) {
            recoveryPending = true;
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastRecovery != 0 && now - lastRecovery < 2_000 && failedChecks == 0) return;
        lastRecovery = now;
        handler.removeCallbacks(renewAccess);
        checkAccess(true);
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener accessChanged = (preferences, key) -> {
        if (closed) return;
        updateWatchlist();
        scheduleAccessCheck(0);
    };
    private SharedPreferences options;
    private List<String> watchlist;
    private String capsuleAsset;
    private boolean touchingCapsule;
    private boolean polling;

    private final SharedPreferences.OnSharedPreferenceChangeListener displayChanged = (preferences, key) -> {
        if (DisplayOptions.OPACITY.equals(key)) syncWindow();
        if (DisplayOptions.RED_UP.equals(key)) render();
        if (IslandLanguage.PREFERENCE.equals(key) && card != null) {
            fillRows(card);
            render();
            scheduleRotation();
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
        }
        if (DisplayOptions.OVERLAY_STYLE.equals(key) && card != null && style != requestedStyle()) showCard();
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener marketChanged = (preferences, key) -> {
        if (MarketData.WATCHLIST_KEY.equals(key) || MarketData.HIDDEN_FLOATING.equals(key)) updateWatchlist();
        if (MarketData.QUOTES_KEY.equals(key)) render();
    };

    static List<String> displayedAssets() {
        return running && activeService != null ? new ArrayList<>(activeService.watchlist) : java.util.Collections.emptyList();
    }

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
        watchlist = data.floatingWatchlist();
        data.observe(marketChanged);
        benefits = new BenefitClient(this);
        benefits.observeAccess(accessChanged);
        IntentFilter wake = new IntentFilter(Intent.ACTION_SCREEN_ON);
        wake.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenReceiver, wake);
        network = getSystemService(ConnectivityManager.class);
        try {
            if (network != null) network.registerDefaultNetworkCallback(connected);
        } catch (RuntimeException unavailable) {
            network = null; // Screen events and the scheduled retry remain available.
        }
        recover();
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
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL, IslandLanguage.text(this, "悬浮卡片"),
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 1,
                MainActivity.settingsIntent(this),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent close = PendingIntent.getService(this, 2,
                new Intent(this, FloatingCardService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.island_mark)
                .setContentTitle(IslandLanguage.text(this, "Nosce Island 悬浮卡片"))
                .setContentText(IslandLanguage.text(this, "自选"))
                .setContentIntent(open).addAction(R.drawable.island_mark, IslandLanguage.text(this, "关闭悬浮卡片"), close)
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
        surface.setVisibility(watchlist.isEmpty() && !data.watchlist().isEmpty() ? View.GONE : View.VISIBLE);
        rows.clear();
        surface.removeAllViews();
        if (isCapsule()) {
            if (!watchlist.contains(capsuleAsset)) capsuleAsset = watchlist.isEmpty() ? null : watchlist.get(0);
            QuoteRow row = new QuoteRow(capsuleAsset);
            row.view.setPadding(dp(10), 0, dp(10), 0);
            LinearLayout figures = new LinearLayout(this);
            figures.setOrientation(LinearLayout.VERTICAL);
            figures.setGravity(Gravity.CENTER);
            figures.addView(row.amount, new LinearLayout.LayoutParams(-1, dp(17)));
            figures.addView(row.change, new LinearLayout.LayoutParams(-1, dp(12)));
            row.view.addView(row.title, new LinearLayout.LayoutParams(0, -1, 2));
            row.view.addView(figures, new LinearLayout.LayoutParams(0, -1, 3));
            surface.addView(row.view, new LinearLayout.LayoutParams(-1, -1));
            rows.add(row);
            return;
        }
        List<String> shown = watchlist.isEmpty() ? java.util.Collections.singletonList(null) : watchlist;
        for (String id : shown) {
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
            if (id == null) {
                title.setText(IslandLanguage.text(FloatingCardService.this, "暂无自选"));
                return;
            }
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
            startActivity((id == null ? MainActivity.marketIntent(this) : TrendActivity.intent(this, id))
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
                    if (moved && canMove()) {
                        params.x = originalX + dx;
                        params.y = originalY + dy;
                        syncWindow();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved) view.performClick();
                    else if (canMove()) savePosition();
                    endTouch();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (moved && canMove()) savePosition();
                    endTouch();
                    return true;
                default:
                    return false;
            }
        }

        private boolean canMove() {
            return !isCapsule() && !options.getBoolean(DisplayOptions.LOCKED, false);
        }

        private void endTouch() {
            if (!isCapsule()) return;
            touchingCapsule = false;
            scheduleRotation();
        }

        private void savePosition() {
            options.edit().putInt(DisplayOptions.RAIL_X, params.x)
                    .putInt(DisplayOptions.RAIL_Y, params.y).apply();
        }
    }

    private void render() {
        if (card == null) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
        boolean offline = !MarketData.isOnline(this);
        for (QuoteRow row : rows) {
            if (row.id == null) {
                row.amount.setText("—");
                row.change.setText(IslandLanguage.text(this, "添加资产"));
                row.view.setContentDescription(IslandLanguage.text(this, "暂无自选，点按添加资产"));
                continue;
            }
            MarketData.Quote quote = quotes.get(row.id);
            row.amount.setText(quote == null ? "—" : StockFeed.isStock(row.id) ? quote.priceLabel(row.id) : quote.amountLabel());
            String status = quote == null && StockFeed.isStock(row.id) ? IslandLanguage.text(this, "暂无报价") : MarketData.quoteStatus(this, quote, offline);
            String delta = status != null ? status : StockFeed.isStock(row.id) && !quote.stockNote(this).isEmpty()
                    ? quote.stockNote(this) : quote.percentageLabel();
            if (!delta.contentEquals(row.change.getText())) row.change.setText(delta);
            Double amountChange = quote == null ? null : quote.movement;
            row.amount.setTextColor(DisplayOptions.changeColor(this, amountChange, true, INK));
            row.change.setTextColor(status != null ? PALE : DisplayOptions.quoteColor(this, quote, true, INK));
            String price = quote == null ? "—" : quote.priceLabel(row.id);
            row.view.setContentDescription(row.id + "，" + price + "，" + delta
                    + IslandLanguage.text(this, "，查看走势"));
        }
    }

    private void updateWatchlist() {
        List<String> current = data.floatingWatchlist();
        if (current.equals(watchlist)) return;
        boolean layoutChanged = current.isEmpty() != watchlist.isEmpty();
        String next = current.isEmpty() ? null : current.get(0);
        for (String asset : current) {
            if (!watchlist.contains(asset)) {
                next = asset;
                break;
            }
        }
        watchlist = current;
        if (visibilityChanged != null) visibilityChanged.run();
        capsuleAsset = next;
        if (card == null) return;
        if (layoutChanged) {
            fillRows(card);
            syncWindow();
            scheduleRotation();
        } else if (isCapsule()) {
            rows.get(0).bindAsset(capsuleAsset);
            scheduleRotation();
        } else {
            fillRows(card);
            syncWindow();
        }
        render();
        refreshSoon();
    }

    private void scheduleAccessCheck(long minimumDelay) {
        handler.removeCallbacks(renewAccess);
        if (closed || renewing) return;
        long delay = benefits.overlayRenewalDelay();
        if (delay >= 0) handler.postDelayed(renewAccess, Math.max(delay, minimumDelay));
    }

    private void checkAccess(boolean recovery) {
        if (closed || renewing) return;
        if (!recovery && benefits.overlayRenewalDelay() != 0) {
            scheduleAccessCheck(0);
            return;
        }
        renewing = true;
        // Serialize with login/removal and recheck after any queued foreground refresh.
        BenefitClient.WORKER.execute(() -> {
            try {
                if (!closed && (benefits.overlayRenewalDelay() == 0 || (recovery && benefits.needsRecovery()))) {
                    benefits.refresh();
                }
                handler.post(() -> finishCheck(true));
            } catch (java.io.IOException | org.json.JSONException unavailable) {
                handler.post(() -> finishCheck(false));
            }
        });
    }

    private void finishCheck(boolean success) {
        if (closed) return;
        renewing = false;
        boolean retryNow = recoveryPending && !success;
        recoveryPending = false;
        failedChecks = success ? 0 : Math.min(6, failedChecks + 1);
        if (success) {
            waitingSince = 0;
            updateWatchlist();
            scheduleAccessCheck(10_000);
        } else {
            if (retryNow) { recover(); return; }
            handler.removeCallbacks(renewAccess);
            handler.postDelayed(renewAccess,
                    Math.min(60_000, 1_000 << failedChecks));
        }
    }

    private void refreshSoon() {
        handler.removeCallbacks(quotePoll);
        if (!polling && card != null) handler.post(quotePoll);
    }

    private void poll() {
        if (closed || polling || card == null) return;
        // Keep the existing rows briefly during reconnection, without requesting
        // multi-asset quotes against an expired grant. A denial applies immediately.
        if (watchlist.size() > 1 && benefits.needsRecovery()) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (waitingSince == 0) {
                waitingSince = now;
                if (!renewing && failedChecks == 0) recover();
            }
            if (now - waitingSince < 20_000) {
                handler.removeCallbacks(quotePoll);
                handler.postDelayed(quotePoll, 1_000);
                return;
            }
        } else {
            waitingSince = 0;
        }
        updateWatchlist();
        if (watchlist.isEmpty()) return;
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
            params.x = camera.isEmpty() ? right / 2 : camera.centerX() - params.width / 2;
            // Keep the touchable pill immediately below the status bar and camera opening.
            params.y = Math.max(statusBarHeight, camera.bottom) + dp(2);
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

    private void readDisplay() {
        camera.setEmpty();
        int statusResource = getResources().getIdentifier("status_bar_height", "dimen", "android");
        statusBarHeight = statusResource == 0 ? dp(24) : getResources().getDimensionPixelSize(statusResource);
        DisplayCutout cutout = null;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = isCapsule() ? manager.getMaximumWindowMetrics() : manager.getCurrentWindowMetrics();
            WindowInsets insets = metrics.getWindowInsets();
            if (isCapsule()) {
                statusBarHeight = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
                screenWidth = metrics.getBounds().width();
                screenHeight = metrics.getBounds().height() - insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom;
                cutout = insets.getDisplayCutout();
                if (cutout == null) cutout = manager.getDefaultDisplay().getCutout();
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
        int count = Math.max(1, watchlist.size());
        return 2 * dp(RAIL_PADDING) + count * dp(RAIL_ROW_HEIGHT) + (count - 1) * dp(1);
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
        benefits.stopObservingAccess(accessChanged);
        unregisterReceiver(screenReceiver);
        if (network != null) network.unregisterNetworkCallback(connected);
        options.unregisterOnSharedPreferenceChangeListener(displayChanged);
        removeCard();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (visibilityChanged != null) visibilityChanged.run();
        super.onDestroy();
    }
}
