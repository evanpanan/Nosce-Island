package com.cooper.nosceisland;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.ScaleGestureDetector;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class TrendActivity extends Activity {
    private static final String ASSET = "asset";
    private static final String CANDLES = "trend_candles";
    private static final long REFRESH_MS = 3_000;
    private static final int TD_STUDY = 1 << 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService quoteWorker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable candleRefresh = this::refreshCandles;
    private final Runnable quoteRefresh = this::refreshQuote;
    private final SharedPreferences.OnSharedPreferenceChangeListener quoteListener = (preferences, key) -> {
        if (MarketData.QUOTES_KEY.equals(key)) readQuote();
    };
    private MarketData data;
    private MarketData.Quote quote;
    private boolean resumed;
    private boolean refreshingQuote;
    private SimpleDateFormat dates;
    private SimpleDateFormat longDates;
    private final TextView[] rangeControls = new TextView[MarketData.TrendRange.values().length];
    private MarketData.TrendRange range = MarketData.TrendRange.QUARTER_HOUR;
    private Future<?> job;
    private int generation;
    private String id;
    private IslandUi ui;
    private TextView title, source, summary, amount, extrema, startDate, endDate, retry;
    private ScrollView scroll;
    private LinearLayout column, datesRow, assetHeading, candleReadout, modes, chartCard, chartFigures;
    private TextView lineMode, candleMode, drawControl, deleteLineControl;
    private TextView backControl, fullScreenAsset;
    private ImageButton fullScreenControl;
    private OnBackInvokedCallback exitChartFullScreen;
    private LinearLayout candleTools;
    private boolean drawing, fullScreen;
    private final String[] studyNames = {"MA", "布林带", "量能", "MACD", "TD"};
    private int studiesMask;
    private final TextView[] candleValues = new TextView[4];
    private Context localized;
    private boolean candles;
    private List<MarketData.TrendPoint> history;
    private ProgressBar progress;
    private View badge;
    private Plot plot;

    static Intent intent(Context context, String id) {
        return new Intent(context, TrendActivity.class).putExtra(ASSET, id);
    }

    @Override protected void onCreate(Bundle state) {
        ui = new IslandUi(this);
        Configuration language = new Configuration(getResources().getConfiguration());
        language.setLocale(IslandLanguage.locale(this));
        localized = createConfigurationContext(language);
        candles = DisplayOptions.settings(this).getBoolean(CANDLES, false);
        studiesMask = DisplayOptions.settings(this).getInt("candle_studies", 0);
        dates = new SimpleDateFormat("MM-dd HH:mm", IslandLanguage.locale(this));
        longDates = new SimpleDateFormat("yyyy-MM-dd", IslandLanguage.locale(this));
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        data = new MarketData(this);
        id = getIntent().getStringExtra(ASSET);
        if (id == null || id.isEmpty()) {
            finish();
            return;
        }
        if (state != null) range = MarketData.TrendRange.valueOf(state.getString("range",
                state.getBoolean("week") ? "FOUR_HOURS" : range.name()));
        setContentView(content());
        showAsset();
        showMode();
        if (candles && state != null && state.getBoolean("chart_full_screen")) setFullScreen(true);
        load(range);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String next = intent.getStringExtra(ASSET);
        if (next == null || next.isEmpty() || next.equals(id)) return;
        setIntent(intent);
        id = next;
        quote = null;
        showAsset();
        load(range);
        readQuote();
        handler.removeCallbacks(quoteRefresh);
        if (resumed) handler.post(quoteRefresh);
    }

    @Override protected void onResume() {
        super.onResume();
        if (column == null) return;
        resumed = true;
        data.observe(quoteListener);
        readQuote();
        handler.post(quoteRefresh);
        if (history != null) handler.post(candleRefresh);
        FloatingCardService.restoreFromActivity(this);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(quoteRefresh);
        handler.removeCallbacks(candleRefresh);
        data.stopObserving(quoteListener);
        super.onPause();
    }

    private void readQuote() {
        MarketData.Quote latest = data.cachedQuotes(Collections.singletonList(id)).get(id);
        MarketData.Quote fresh = latest == null || latest.stale() ? null : latest;
        boolean changed = quote == null || fresh == null
                ? quote != fresh : quote.price != fresh.price || !Objects.equals(quote.movement, fresh.movement);
        quote = fresh;
        if (changed && history != null && plot.isShown()) {
            plot.updateScale();
            plot.select(plot.selected);
        }
    }

    private void refreshQuote() {
        if (!resumed || refreshingQuote) return;
        readQuote();
        if (!data.watchlist().contains(id) || (quote != null && System.currentTimeMillis() - quote.receivedAt < REFRESH_MS)) {
            handler.postDelayed(quoteRefresh, REFRESH_MS);
            return;
        }
        String asset = id;
        refreshingQuote = true;
        quoteWorker.submit(() -> {
            try {
                data.refreshQuotes(Collections.singletonList(asset));
            } finally {
                runOnUiThread(() -> {
                    refreshingQuote = false;
                    if (!resumed) return;
                    readQuote();
                    handler.postDelayed(quoteRefresh, asset.equals(id) ? REFRESH_MS : 0);
                });
            }
        });
    }

    private ScrollView content() {
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(ui.paper);
        scroll.setVerticalScrollBarEnabled(false);
        column = ui.column();
        scroll.addView(column);
        applyChartPadding(0, 0, 0, 0);
        if (Build.VERSION.SDK_INT >= 30) {
            column.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                applyChartPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        backControl = ui.button(IslandLanguage.text(this, "‹  返回"), 14, this::finish);
        backControl.setContentDescription(IslandLanguage.text(this, "返回"));
        column.addView(backControl, new LinearLayout.LayoutParams(-2, -2));
        assetHeading = ui.row();
        LinearLayout identity = ui.column();
        identity.setPadding(ui.dp(10), 0, 0, 0);
        title = ui.text("", 27, ui.ink, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        identity.addView(title);
        source = ui.text("", 12, ui.secondary, false);
        identity.addView(source);
        assetHeading.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        ui.add(column, assetHeading, 15);

        LinearLayout controls = ui.row();
        controls.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        controls.setBackground(ui.background(ui.surface, 17, ui.border));
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = ui.button(IslandLanguage.text(this, option.title), 12, () -> {
                if (option != range || retry.getVisibility() == View.VISIBLE) load(option);
            });
            control.setPadding(ui.dp(2), 0, ui.dp(2), 0);
            control.setMinWidth(0);
            rangeControls[option.ordinal()] = control;
            controls.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
        }
        modes = ui.row();
        modes.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        modes.setBackground(ui.background(ui.surface, 17, ui.border));
        lineMode = ui.button(localized.getString(R.string.trend_line), 13, () -> selectMode(false));
        candleMode = ui.button(localized.getString(R.string.trend_candles), 13, () -> selectMode(true));
        modes.addView(lineMode, new LinearLayout.LayoutParams(0, -2, 1));
        modes.addView(candleMode, new LinearLayout.LayoutParams(0, -2, 1));
        ui.add(column, modes, 8);

        candleTools = ui.row();
        candleTools.setGravity(Gravity.END);
        fullScreenAsset = ui.text("", 15, ui.ink, true);
        fullScreenAsset.setSingleLine(true);
        fullScreenAsset.setVisibility(View.GONE);
        candleTools.addView(fullScreenAsset, new LinearLayout.LayoutParams(0, -2, 1));
        candleTools.addView(ui.button(IslandLanguage.text(this, "指标"), 13, this::chooseStudies));
        drawControl = ui.button(IslandLanguage.text(this, "画线"), 13, () -> setDrawing(!drawing));
        candleTools.addView(drawControl);
        deleteLineControl = ui.button(IslandLanguage.text(this, "删除"), 13, () -> plot.deleteSelectedLine());
        deleteLineControl.setContentDescription(IslandLanguage.text(this, "删除趋势线"));
        deleteLineControl.setVisibility(View.GONE);
        candleTools.addView(deleteLineControl);
        fullScreenControl = new ImageButton(this);
        fullScreenControl.setImageResource(R.drawable.chart_expand);
        fullScreenControl.setColorFilter(ui.ink);
        fullScreenControl.setBackground(ui.interactive(ui.tint, 14, Color.TRANSPARENT));
        fullScreenControl.setContentDescription(IslandLanguage.text(this, "全屏"));
        fullScreenControl.setOnClickListener(view -> setFullScreen(!fullScreen));
        candleTools.addView(fullScreenControl, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        ui.add(column, candleTools, 8);
        ui.add(column, controls, 8);

        chartCard = ui.column();
        chartCard.setPadding(ui.dp(13), ui.dp(13), ui.dp(13), ui.dp(13));
        chartCard.setBackground(ui.background(ui.surface, 22, ui.border));
        chartFigures = ui.column();
        summary = ui.text("", 12, ui.secondary, false);
        chartFigures.addView(summary);
        amount = ui.text("", 29, ui.ink, true);
        chartFigures.addView(amount);
        chartCard.addView(chartFigures);

        candleReadout = ui.row();
        int[] fields = {R.string.trend_open, R.string.trend_high, R.string.trend_low, R.string.trend_close};
        for (int i = 0; i < fields.length; i++) {
            LinearLayout quotes = ui.column();
            quotes.addView(ui.text(localized.getString(fields[i]), 11, ui.secondary, false));
            TextView value = ui.text("", 13, ui.ink, true);
            value.setSingleLine(true);
            value.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            quotes.addView(value, new LinearLayout.LayoutParams(-1, -2));
            candleValues[i] = value;
            LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, -2, 1);
            if (i < fields.length - 1) position.rightMargin = ui.dp(3);
            candleReadout.addView(quotes, position);
        }
        candleReadout.setVisibility(View.GONE);
        ui.add(chartCard, candleReadout, 8);
        progress = new ProgressBar(this);
        LinearLayout.LayoutParams loading = new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26));
        loading.gravity = Gravity.CENTER_HORIZONTAL;
        loading.topMargin = loading.bottomMargin = ui.dp(24);
        chartCard.addView(progress, loading);
        retry = ui.button(IslandLanguage.text(this, "重试"), 14, () -> load(range));
        retry.setVisibility(View.GONE);
        ui.add(chartCard, retry, 12);

        plot = new Plot();
        chartCard.addView(plot, new LinearLayout.LayoutParams(-1, ui.dp(260)));
        datesRow = ui.row();
        startDate = ui.text("", 11, ui.secondary, false);
        endDate = ui.text("", 11, ui.secondary, false);
        endDate.setGravity(Gravity.END);
        datesRow.addView(startDate, new LinearLayout.LayoutParams(0, -2, 1));
        datesRow.addView(endDate, new LinearLayout.LayoutParams(0, -2, 1));
        chartCard.addView(datesRow);
        ui.add(column, chartCard, 12);
        extrema = ui.text("", 12, ui.secondary, false);
        extrema.setGravity(Gravity.CENTER);
        ui.add(column, extrema, 12);
        return scroll;
    }

    private void applyChartPadding(int left, int top, int right, int bottom) {
        int horizontal = ui.dp(fullScreen ? 8 : 16);
        column.setPadding(horizontal + left, ui.dp(fullScreen ? 4 : 12) + top,
                horizontal + right, ui.dp(fullScreen ? 4 : 20) + bottom);
    }

    private void setFullScreen(boolean enabled) {
        if (Build.VERSION.SDK_INT >= 33 && fullScreen != enabled) {
            if (enabled) {
                exitChartFullScreen = () -> setFullScreen(false);
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, exitChartFullScreen);
            } else {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(exitChartFullScreen);
                exitChartFullScreen = null;
            }
        }
        fullScreen = enabled;
        int detailVisibility = enabled ? View.GONE : View.VISIBLE;
        backControl.setVisibility(detailVisibility);
        assetHeading.setVisibility(detailVisibility);
        modes.setVisibility(detailVisibility);
        chartFigures.setOrientation(enabled ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        chartFigures.setGravity(Gravity.CENTER_VERTICAL);
        summary.setLayoutParams(new LinearLayout.LayoutParams(enabled ? 0 : -1, -2, enabled ? 1 : 0));
        amount.setLayoutParams(new LinearLayout.LayoutParams(enabled ? -2 : -1, -2));
        amount.setTextSize(enabled ? 15 : 29);
        extrema.setVisibility(!enabled && plot.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
        fullScreenAsset.setVisibility(enabled ? View.VISIBLE : View.GONE);
        fullScreenControl.setImageResource(enabled ? R.drawable.chart_collapse : R.drawable.chart_expand);
        fullScreenControl.setContentDescription(IslandLanguage.text(this, enabled ? "退出全屏" : "全屏"));

        LinearLayout.LayoutParams cardLayout = (LinearLayout.LayoutParams) chartCard.getLayoutParams();
        cardLayout.height = enabled ? 0 : LinearLayout.LayoutParams.WRAP_CONTENT;
        cardLayout.weight = enabled ? 1 : 0;
        cardLayout.topMargin = ui.dp(enabled ? 4 : 12);
        chartCard.setLayoutParams(cardLayout);
        int padding = ui.dp(enabled ? 5 : 13);
        chartCard.setPadding(padding, padding, padding, padding);
        chartCard.setBackground(ui.background(ui.surface, enabled ? 8 : 22, ui.border));
        plot.setMinimumHeight(enabled ? ui.dp(160) : 0);
        plot.setLayoutParams(new LinearLayout.LayoutParams(-1, enabled ? 0 : ui.dp(260), enabled ? 1 : 0));
        scroll.setFillViewport(enabled);
        scroll.scrollTo(0, 0);

        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                if (enabled) {
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    controller.hide(WindowInsets.Type.systemBars());
                } else controller.show(WindowInsets.Type.systemBars());
            }
            column.requestApplyInsets();
        } else {
            getWindow().getDecorView().setSystemUiVisibility(enabled
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0);
            applyChartPadding(0, 0, 0, 0);
        }
    }

    private void showAsset() {
        MarketData.Asset asset = new MarketData.Asset(id);
        if (badge != null) assetHeading.removeView(badge);
        badge = ui.coin(asset.symbol, 39);
        assetHeading.addView(badge, 0);
        title.setText(asset.symbol + IslandLanguage.text(this, " 走势"));
        fullScreenAsset.setText(asset.symbol);
        showSource();
    }

    private void showSource() {
        source.setText(IslandLanguage.text(this, candles ? "成交 K 线" : "成交价格走势"));
    }

    private void chooseStudies() {
        String[] labels = new String[studyNames.length];
        boolean[] selections = new boolean[studyNames.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = IslandLanguage.text(this, studyNames[i]);
            selections[i] = (studiesMask & (1 << i)) != 0;
        }
        new AlertDialog.Builder(this).setTitle(IslandLanguage.text(this, "指标"))
                .setMultiChoiceItems(labels, selections, (dialog, which, checked) -> {
                    studiesMask = checked ? studiesMask | 1 << which : studiesMask & ~(1 << which);
                    DisplayOptions.settings(this).edit().putInt("candle_studies", studiesMask).apply();
                    if (history != null) showHistory(-1);
                })
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void setDrawing(boolean enabled) {
        drawing = enabled;
        drawControl.setText(IslandLanguage.text(this, enabled ? "正在画线" : "画线"));
        styleSelector(drawControl, enabled);
        if (plot != null) {
            plot.removeCallbacks(plot.beginInspection);
            plot.startAnchor = null;
            plot.preview = null;
            plot.clearLineSelection();
            if (enabled) plot.select(-1);
            plot.invalidate();
        }
    }

    private void selectMode(boolean useCandles) {
        if (candles == useCandles) return;
        long time = plot.selected >= 0 && history != null ? plot.points.get(plot.selected).time : -1;
        candles = useCandles;
        setDrawing(false);
        DisplayOptions.settings(this).edit().putBoolean(CANDLES, candles).apply();
        showMode();
        showSource();
        if (history != null) showHistory(time);
    }

    private void showMode() {
        styleSelector(lineMode, !candles);
        styleSelector(candleMode, candles);
        candleTools.setVisibility(candles ? View.VISIBLE : View.GONE);
    }

    private void styleSelector(TextView control, boolean selected) {
        control.setSelected(selected);
        control.setTextColor(selected ? ui.accent : ui.secondary);
        control.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 12, Color.TRANSPARENT));
    }

    private void load(MarketData.TrendRange next) {
        range = next;
        setDrawing(false);
        history = null;
        handler.removeCallbacks(candleRefresh);
        int request = ++generation;
        if (job != null) job.cancel(true);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = rangeControls[option.ordinal()];
            boolean selected = option == range;
            styleSelector(control, selected);
        }
        summary.setText(IslandLanguage.text(this, "正在加载走势…"));
        amount.setText("");
        progress.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        setChartVisible(false);
        String asset = id;
        job = worker.submit(() -> {
            try {
                List<MarketData.TrendPoint> points = MarketData.trend(asset, next);
                runOnUiThread(() -> { if (current(request)) render(points); });
            } catch (Exception failure) {
                runOnUiThread(() -> { if (current(request)) showError(IslandLanguage.text(this, "暂时无法加载走势")); });
            }
        });
    }

    private boolean current(int request) { return request == generation && !isFinishing() && !isDestroyed(); }

    private void showError(String message) {
        progress.setVisibility(View.GONE);
        summary.setText(message);
        retry.setVisibility(View.VISIBLE);
    }

    private void render(List<MarketData.TrendPoint> points) {
        history = points;
        showHistory(-1, false);
        if (resumed) handler.postDelayed(candleRefresh, REFRESH_MS);
    }

    private void refreshCandles() {
        if (!resumed || history == null) return;
        String asset = id;
        MarketData.TrendRange requestedRange = range;
        int request = generation;
        long latestClose = history.isEmpty() ? 0 : history.get(history.size() - 1).time;
        job = worker.submit(() -> {
            List<MarketData.TrendPoint> recent;
            try {
                recent = MarketData.trend(asset, requestedRange, latestClose);
            } catch (Exception failure) {
                recent = Collections.emptyList();
            }
            List<MarketData.TrendPoint> received = recent;
            runOnUiThread(() -> {
                if (!current(request) || !resumed) return;
                if (!received.isEmpty()) {
                    TreeMap<Long, MarketData.TrendPoint> merged = new TreeMap<>();
                    for (MarketData.TrendPoint point : history) merged.put(point.time, point);
                    for (MarketData.TrendPoint point : received) merged.put(point.time, point);
                    long oldest = System.currentTimeMillis() - requestedRange.window;
                    while (!merged.isEmpty() && merged.firstKey() < oldest) merged.pollFirstEntry();
                    long selectedTime = plot.selected < 0 ? -1 : plot.points.get(plot.selected).time;
                    history = new ArrayList<>(merged.values());
                    showHistory(selectedTime, true);
                }
                handler.removeCallbacks(candleRefresh);
                handler.postDelayed(candleRefresh, REFRESH_MS);
            });
        });
    }

    private void showHistory(long selectedTime) { showHistory(selectedTime, false); }

    private void showHistory(long selectedTime, boolean preserveViewport) {
        List<MarketData.TrendPoint> points = history;
        if (candles) {
            points = new ArrayList<>();
            for (MarketData.TrendPoint point : history) if (point.hasCandle()) points.add(point);
        }
        if (points.size() < 2) {
            amount.setText("");
            setChartVisible(false);
            showError(candles ? localized.getString(R.string.trend_candles_insufficient)
                    : IslandLanguage.text(this, "所选时间段内的历史收盘数据不足"));
            return;
        }
        progress.setVisibility(View.GONE);
        retry.setVisibility(View.GONE);
        plot.update(points, preserveViewport);
        int index = -1;
        for (int i = 0; i < points.size(); i++) {
            if (points.get(i).time == selectedTime) {
                index = i;
                break;
            }
        }
        plot.select(index);
        extrema.setText(IslandLanguage.text(this, "最低 ") + format(plot.low) + IslandLanguage.text(this, "     最高 ") + format(plot.high));
        startDate.setText(pointDate(candles ? (long) plot.screenStart : points.get(0).time));
        endDate.setText(pointDate(candles ? (long) (plot.screenStart + plot.screenSpan) : points.get(points.size() - 1).time));
        setChartVisible(true);
    }

    private void readPoint(MarketData.TrendPoint point, boolean selected) {
        boolean mark = !selected && quote != null;
        if (mark) {
            summary.setText(IslandLanguage.text(this, "合约标记价"));
        } else if (point.time > System.currentTimeMillis()) {
            summary.setText(IslandLanguage.text(this, "最新成交价"));
        } else {
            summary.setText(IslandLanguage.text(this, selected ? "历史收盘" : "最近收盘") + " · " + pointDate(point.time));
        }
        amount.setText(mark ? quote.priceLabel(id) : format(point.close));
        amount.setTextColor(mark ? DisplayOptions.changeColor(this, quote.movement, ui.dark, ui.ink) : ui.ink);
        if (candles) {
            double[] values = {point.open, point.high, point.low, point.close};
            for (int i = 0; i < values.length; i++) {
                candleValues[i].setText(new MarketData.Quote(values[i], null, 0).amountLabel());
            }
        }
    }

    private void setChartVisible(boolean visible) {
        int state = visible ? View.VISIBLE : View.GONE;
        plot.setVisibility(state);
        drawControl.setEnabled(visible);
        if (!visible) plot.clearLineSelection();
        candleReadout.setVisibility(visible && candles ? View.VISIBLE : View.GONE);
        extrema.setVisibility(visible && !fullScreen ? View.VISIBLE : View.GONE);
        datesRow.setVisibility(state);
    }

    private String format(double price) { return new MarketData.Quote(price, null, 0).priceLabel(id); }
    private String pointDate(long time) {
        return (range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK ? longDates : dates)
                .format(new Date(time));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("range", range.name());
        out.putBoolean("chart_full_screen", fullScreen);
        super.onSaveInstanceState(out);
    }

    @Override public void onBackPressed() {
        if (fullScreen) setFullScreen(false);
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (job != null) job.cancel(true);
        quoteWorker.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }

    private static final class Anchor {
        final long time;
        final double price;
        Anchor(long time, double price) { this.time = time; this.price = price; }
    }

    private static final class Segment {
        final Anchor start, end;
        Segment(Anchor start, Anchor end) { this.start = start; this.end = end; }
    }

    private enum LinePart { START, END, BODY }

    private static final class LineHit {
        final int index;
        final LinePart part;
        LineHit(int index, LinePart part) { this.index = index; this.part = part; }
    }

    private final class Plot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect markDash = new DashPathEffect(new float[]{ui.dp(4), ui.dp(3)}, 0);
        private final Path graph = new Path();
        private final Path area = new Path();
        private final String[] axis = new String[4];
        private final int touchSlop = ViewConfiguration.get(TrendActivity.this).getScaledTouchSlop();
        private List<MarketData.TrendPoint> points = Collections.emptyList();
        private double low, high, floor, ceiling;
        private long minGap;
        private int selected = -1;
        private float downX, downY;
        private boolean dragging, scrubbing, multiTouch, hadAnchor;
        private float cursorLevel = Float.NaN;
        private final Runnable beginInspection = () -> {
            if (!candles || drawing || dragging || multiTouch || !isShown() || points.size() < 2) return;
            clearLineSelection();
            scrubbing = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            inspectCandle(downX, downY);
        };
        private double screenStart, screenSpan, latestStart, latestSpan;
        private float lastX;
        private Anchor startAnchor, preview;
        private final List<Segment> lines = new ArrayList<>();
        private int selectedLine = -1;
        private LineHit pressedLine;
        private Segment editedLine;
        private double[][] averages, bands, macd;
        private int[] tdCounts;
        private final Path tdBadge = new Path();
        private final ScaleGestureDetector pinch;

        Plot() {
            super(TrendActivity.this);
            setFocusable(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            pinch = new ScaleGestureDetector(TrendActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    select(-1);
                    return candles && !drawing;
                }
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    double fraction = Math.max(0, Math.min(1, (detector.getFocusX() - left()) / (right() - left())));
                    double maxSpan = points.get(points.size() - 1).time - points.get(0).time + minGap;
                    double next = Math.min(maxSpan, Math.max(Math.min(maxSpan, minGap * 8.0), screenSpan / detector.getScaleFactor()));
                    screenStart += (screenSpan - next) * fraction;
                    screenSpan = next;
                    viewportChanged();
                    return true;
                }
            });
        }

        private String lineKey() { return "trend_lines/" + id + "/" + range.name(); }

        private void loadLines() {
            clearLineSelection();
            lines.clear();
            try {
                JSONArray saved = new JSONArray(DisplayOptions.settings(TrendActivity.this).getString(lineKey(), "[]"));
                for (int i = 0; i < saved.length(); i++) {
                    JSONArray row = saved.getJSONArray(i);
                    lines.add(new Segment(new Anchor(row.getLong(0), row.getDouble(1)),
                            new Anchor(row.getLong(2), row.getDouble(3))));
                }
            } catch (JSONException ignored) { lines.clear(); }
        }

        void saveLines() {
            JSONArray saved = new JSONArray();
            try {
                for (Segment line : lines) saved.put(new JSONArray().put(line.start.time).put(line.start.price)
                        .put(line.end.time).put(line.end.price));
                DisplayOptions.settings(TrendActivity.this).edit().putString(lineKey(), saved.toString()).apply();
            } catch (JSONException ignored) { }
        }

        private void selectLine(int index) {
            selectedLine = index;
            deleteLineControl.setVisibility(index >= 0 ? View.VISIBLE : View.GONE);
            invalidate();
        }

        private void clearLineSelection() {
            pressedLine = null;
            editedLine = null;
            selectLine(-1);
        }

        private void deleteSelectedLine() {
            if (selectedLine < 0 || selectedLine >= lines.size()) return;
            lines.remove(selectedLine);
            clearLineSelection();
            saveLines();
        }

        boolean atLatest() { return screenStart == latestStart && screenSpan == latestSpan; }

        void resetViewport() {
            screenStart = latestStart;
            screenSpan = latestSpan;
            if (!points.isEmpty()) {
                startDate.setText(pointDate((long) screenStart));
                endDate.setText(pointDate((long) (screenStart + screenSpan)));
                select(-1);
            }
        }

        private void viewportChanged() {
            double first = points.get(0).time - minGap / 2d;
            double last = points.get(points.size() - 1).time + minGap / 2d;
            screenStart = Math.max(first, Math.min(last - screenSpan * .25, screenStart));
            startDate.setText(pointDate((long) screenStart));
            endDate.setText(pointDate((long) (screenStart + screenSpan)));
            select(-1);
        }

        void update(List<MarketData.TrendPoint> values, boolean preserveViewport) {
            boolean keepViewport = preserveViewport && candles && !points.isEmpty() && !atLatest();
            boolean followWithOffset = keepViewport && screenStart + screenSpan >= latestStart + latestSpan;
            double offset = screenStart + screenSpan - latestStart - latestSpan;
            points = values;
            MarketData.TrendPoint first = values.get(0);
            low = candles ? first.low : first.close;
            high = candles ? first.high : first.close;
            minGap = Long.MAX_VALUE;
            for (int i = 1; i < values.size(); i++) {
                MarketData.TrendPoint point = values.get(i);
                low = Math.min(low, candles ? point.low : point.close);
                high = Math.max(high, candles ? point.high : point.close);
                minGap = Math.min(minGap, point.time - values.get(i - 1).time);
            }
            latestStart = values.get(Math.max(0, values.size() - 64)).time - minGap / 2d;
            latestSpan = values.get(values.size() - 1).time + minGap / 2d - latestStart;
            if (keepViewport) {
                if (followWithOffset) screenStart = latestStart + latestSpan + offset - screenSpan;
                screenStart = Math.max(first.time - minGap / 2d, screenStart);
            } else {
                screenStart = latestStart;
                screenSpan = latestSpan;
            }
            if (!preserveViewport) loadLines();
            double[] closes = new double[values.size()];
            for (int i = 0; i < values.size(); i++) closes[i] = values.get(i).close;
            tdCounts = (studiesMask & TD_STUDY) != 0 ? TdSequence.counts(closes) : null;
            averages = new double[][]{average(closes, 5), average(closes, 10), average(closes, 20)};
            bands = new double[][]{new double[values.size()], averages[2], new double[values.size()]};
            Arrays.fill(bands[0], Double.NaN);
            Arrays.fill(bands[2], Double.NaN);
            for (int i = 19; i < closes.length; i++) {
                double variance = 0, center = bands[1][i];
                for (int j = i - 19; j <= i; j++) variance += Math.pow(closes[j] - center, 2);
                double width = 2 * Math.sqrt(variance / 20);
                bands[0][i] = center + width;
                bands[2][i] = center - width;
                if (candles && (studiesMask & 2) != 0) {
                    low = Math.min(low, bands[2][i]);
                    high = Math.max(high, bands[0][i]);
                }
            }
            double[] fast = ema(closes, 12), slow = ema(closes, 26), main = new double[values.size()];
            for (int i = 0; i < main.length; i++) main[i] = fast[i] - slow[i];
            double[] signal = ema(main, 9);
            macd = new double[][]{main, signal};
            updateScale();
            setContentDescription(new MarketData.Asset(id).symbol + " "
                    + IslandLanguage.text(TrendActivity.this, range.title)
                    + (candles ? " " + localized.getString(R.string.trend_candles_chart)
                    : " " + IslandLanguage.text(TrendActivity.this, "成交价格走势")));
        }

        void updateScale() {
            double min = quote == null ? low : Math.min(low, quote.price);
            double max = quote == null ? high : Math.max(high, quote.price);
            double pad = max == min ? max * .005 : (max - min) * .07;
            floor = Math.max(0, min - pad);
            ceiling = max + pad;
            DecimalFormat labels = new DecimalFormat(max >= 1000 ? "#,##0" : max >= 1 ? "0.00" : "0.0000##");
            for (int row = 0; row < axis.length; row++) {
                axis[row] = labels.format(ceiling - (ceiling - floor) * row / (axis.length - 1));
            }
        }

        void select(int index) {
            if (points.isEmpty()) return;
            selected = index;
            if (index < 0) cursorLevel = Float.NaN;
            readPoint(points.get(index < 0 ? points.size() - 1 : index), index >= 0);
            invalidate();
        }

        private double[] average(double[] source, int length) {
            double[] output = new double[source.length];
            Arrays.fill(output, Double.NaN);
            double total = 0;
            for (int i = 0; i < source.length; i++) {
                total += source[i];
                if (i >= length) total -= source[i - length];
                if (i >= length - 1) output[i] = total / length;
            }
            return output;
        }

        private double[] ema(double[] source, int period) {
            double[] result = new double[source.length];
            Arrays.fill(result, Double.NaN);
            double sum = 0, last = Double.NaN;
            int count = 0;
            for (int i = 0; i < source.length; i++) {
                if (!Double.isFinite(source[i])) continue;
                if (count < period) {
                    sum += source[i];
                    if (++count == period) last = sum / period;
                } else {
                    last += (source[i] - last) * 2 / (period + 1);
                }
                result[i] = last;
            }
            return result;
        }

        private float pricePaneBottom() {
            int panels = candles ? Integer.bitCount(studiesMask & 12) : 0;
            return getHeight() - ui.dp(14 + 46 * panels);
        }

        private int tdInset() {
            return candles && (studiesMask & TD_STUDY) != 0 ? ui.dp(20) : 0;
        }

        private float priceTop() { return ui.dp(14) + tdInset(); }

        private float priceBottom() { return pricePaneBottom() - tdInset(); }

        private float left() { return ui.dp(5); }

        private float right() {
            paint.setTextSize(ui.dp(10));
            float label = 0;
            for (String tick : axis) label = Math.max(label, paint.measureText(tick));
            return Math.max(left() + 1, getWidth() - label - ui.dp(10));
        }

        private long lineTipTime() {
            long latestClose = points.get(points.size() - 1).time;
            return quote == null ? latestClose : Math.max(latestClose, quote.receivedAt);
        }

        private float timeX(long time, float left, float right) {
            double start = candles ? screenStart : points.get(0).time;
            double span = candles ? screenSpan : lineTipTime() - start;
            return left + (right - left) * (float) ((time - start) / span);
        }

        private float xAt(MarketData.TrendPoint point, float left, float right) {
            return timeX(point.time, left, right);
        }

        private Anchor anchor(float x, float y) {
            float top = priceTop(), bottom = priceBottom();
            double fraction = Math.max(0, Math.min(1, (x - left()) / (right() - left())));
            double level = Math.max(0, Math.min(1, (bottom - y) / (bottom - top)));
            return new Anchor(Math.round(screenStart + screenSpan * fraction), floor + level * (ceiling - floor));
        }
        private float yAt(double close, float top, float bottom) {
            return bottom - (bottom - top) * (float) ((close - floor) / (ceiling - floor));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (points.size() < 2) return;
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            paint.setStrokeWidth(ui.dp(1));
            paint.setStyle(Paint.Style.FILL);
            for (int row = 0; row < axis.length; row++) {
                float y = top + (bottom - top) * row / (axis.length - 1);
                paint.setColor(ui.border);
                canvas.drawLine(left, y, right, y, paint);
                paint.setColor(ui.secondary);
                canvas.drawText(axis[row], right + ui.dp(6), y + ui.dp(3), paint);
            }
            if (candles) {
                drawCandles(canvas, left, top, right, bottom);
                drawStudies(canvas, left, top, right, bottom);
                float tip = xAt(points.get(points.size() - 1), left, right);
                if (quote != null && tip >= left && tip <= right) {
                    float mark = yAt(quote.price, top, bottom);
                    paint.setColor(ui.accent);
                    paint.setAlpha(155);
                    paint.setStrokeWidth(ui.dp(1));
                    paint.setPathEffect(markDash);
                    canvas.drawLine(left, mark, right, mark, paint);
                    paint.setPathEffect(null);
                }
                canvas.save();
                canvas.clipRect(left, top, right, bottom);
                paint.setColor(ui.ink);
                paint.setStrokeWidth(ui.dp(2));
                for (int i = 0; i < lines.size(); i++) {
                    if (i == selectedLine) continue;
                    Segment line = lines.get(i);
                    drawSegment(canvas, line.start, line.end, left, top, right, bottom);
                }
                if (startAnchor != null && preview != null) drawSegment(canvas, startAnchor, preview, left, top, right, bottom);
                if (startAnchor != null) canvas.drawCircle(timeX(startAnchor.time, left, right), yAt(startAnchor.price, top, bottom), ui.dp(3), paint);
                if (selectedLine >= 0) {
                    Segment line = editedLine == null ? lines.get(selectedLine) : editedLine;
                    paint.setColor(ui.accent);
                    drawSegment(canvas, line.start, line.end, left, top, right, bottom);
                    drawHandle(canvas, line.start, left, top, right, bottom);
                    drawHandle(canvas, line.end, left, top, right, bottom);
                }
                canvas.restore();
                if (tdCounts != null) drawTD(canvas, left, top, right, bottom);
            } else drawLine(canvas, left, top, right, bottom);

            if (selected < 0) return;
            MarketData.TrendPoint point = points.get(selected);
            float x = xAt(point, left, right);
            if (candles) {
                drawCrosshair(canvas, point, x, left, right, top, bottom);
                return;
            }
            float y = yAt(linePrice(selected), top, bottom);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(ui.secondary);
            canvas.drawLine(x, top, x, bottom, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ui.surface);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setColor(ui.accent);
            canvas.drawCircle(x, y, ui.dp(3), paint);
        }

        private void drawCrosshair(Canvas canvas, MarketData.TrendPoint candle, float x,
                                   float left, float right, float top, float bottom) {
            if (x < left || x > right) return;
            float y = Float.isNaN(cursorLevel) ? yAt(candle.close, top, bottom) : top + cursorLevel * (bottom - top);
            double value = floor + (bottom - y) / (bottom - top) * (ceiling - floor);
            paint.setColor(ui.secondary);
            paint.setStrokeWidth(ui.dp(1));
            paint.setPathEffect(markDash);
            canvas.drawLine(x, top, x, getHeight() - ui.dp(14), paint);
            canvas.drawLine(left, y, right, y, paint);
            paint.setPathEffect(null);

            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(ui.dp(10));
            String label = new MarketData.Quote(value, null, 0).amountLabel();
            float maxWidth = getWidth() - right - ui.dp(4);
            if (paint.measureText(label) > maxWidth) {
                paint.setTextSize(paint.getTextSize() * maxWidth / paint.measureText(label));
            }
            paint.setColor(ui.ink);
            canvas.drawRoundRect(right + ui.dp(1), y - ui.dp(8), getWidth(), y + ui.dp(8),
                    ui.dp(3), ui.dp(3), paint);
            paint.setColor(ui.surface);
            canvas.drawText(label, right + ui.dp(3), y - (paint.ascent() + paint.descent()) / 2, paint);
        }

        private double linePrice(int index) {
            MarketData.TrendPoint point = points.get(index);
            return quote != null && index == points.size() - 1 && point.time > System.currentTimeMillis()
                    ? quote.price : point.close;
        }

        private void drawLine(Canvas canvas, float left, float top, float right, float bottom) {
            graph.reset();
            for (int index = 0; index < points.size(); index++) {
                MarketData.TrendPoint point = points.get(index);
                float x = xAt(point, left, right), y = yAt(linePrice(index), top, bottom);
                if (index == 0) graph.moveTo(x, y);
                else graph.lineTo(x, y);
            }

            MarketData.TrendPoint latest = points.get(points.size() - 1);
            double livePrice = quote != null ? quote.price : latest.close;
            if (lineTipTime() > latest.time) graph.lineTo(right, yAt(livePrice, top, bottom));

            area.set(graph);
            area.lineTo(right, bottom);
            area.lineTo(left, bottom);
            area.close();
            paint.setShader(new LinearGradient(0, top, 0, bottom, ui.accent & 0x00ffffff | 0x32000000,
                    ui.accent & 0x00ffffff, Shader.TileMode.CLAMP));
            canvas.drawPath(area, paint);
            paint.setShader(null);
            paint.setColor(ui.accent);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(graph, paint);
            if (quote != null || latest.time > System.currentTimeMillis()) {
                drawLivePoint(canvas, right, yAt(livePrice, top, bottom));
            }
        }

        private void drawLivePoint(Canvas canvas, float x, float y) {
            boolean animate = resumed && ValueAnimator.areAnimatorsEnabled();
            double breath = (1 - Math.cos(SystemClock.uptimeMillis() % 2200 / 2200d * 2 * Math.PI)) / 2;
            float radius = ui.dp(1) * (animate ? (float) (6.5 + 6.5 * breath) : 8.5f);
            int opacity = (int) (255 * (animate ? .20 + .36 * breath : .32));
            int clear = ui.accent & 0x00ffffff;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(x, y, radius, clear | opacity << 24, clear, Shader.TileMode.CLAMP));
            canvas.drawCircle(x, y, radius, paint);
            paint.setShader(null);
            paint.setColor(ui.accent);
            canvas.drawCircle(x, y, ui.dp(1) * 3.5f, paint);
            if (animate) postInvalidateDelayed(42);
        }

        private void drawCandles(Canvas canvas, float left, float top, float right, float bottom) {
            float half = candleHalfWidth(left, right);
            int up = DisplayOptions.changeColor(TrendActivity.this, 1d, ui.dark, ui.secondary);
            int down = DisplayOptions.changeColor(TrendActivity.this, -1d, ui.dark, ui.secondary);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(ui.dp(1));
            paint.setStrokeCap(Paint.Cap.BUTT);
            canvas.save();
            canvas.clipRect(left, top, right, bottom);
            for (MarketData.TrendPoint point : points) {
                float x = xAt(point, left, right);
                float open = yAt(point.open, top, bottom), close = yAt(point.close, top, bottom);
                paint.setColor(point.close > point.open ? up : point.close < point.open ? down : ui.secondary);
                canvas.drawLine(x, yAt(point.high, top, bottom), x, yAt(point.low, top, bottom), paint);
                float center = (open + close) / 2f;
                float body = Math.max(ui.dp(1) / 2f, Math.abs(open - close) / 2f);
                canvas.drawRect(x - half, center - body, x + half, center + body, paint);
            }
            canvas.restore();
        }

        private float candleHalfWidth(float left, float right) {
            return Math.max(.65f, Math.min(ui.dp(7), (right - left) * .31f * minGap / (float) screenSpan));
        }

        private void drawTD(Canvas canvas, float left, float top, float right, float bottom) {
            float density = getResources().getDisplayMetrics().density;
            double spacingDp = (right - left) * range.duration / screenSpan / density;
            canvas.save();
            canvas.clipRect(left, ui.dp(14), right, pricePaneBottom());
            paint.setTextSize(density * 10.5f);
            paint.setTextAlign(Paint.Align.CENTER);
            float baseline = -(paint.ascent() + paint.descent()) / 2;
            paint.setStrokeWidth(density * .9f);
            for (int i = 0; i < tdCounts.length; i++) {
                int count = tdCounts[i];
                if (!TdSequence.shouldShow(count, spacingDp)) continue;
                MarketData.TrendPoint candle = points.get(i);
                float x = xAt(candle, left, right);
                if (x < left || x > right) continue;
                boolean above = count > 0;
                boolean milestone = TdSequence.isMilestone(count);
                int value = Math.abs(count);
                int color = above ? (ui.dark ? 0xff60cb9e : 0xff23775c)
                                  : (ui.dark ? 0xffed8187 : 0xffa7474b);
                int fill = above ? 0xff23775c : 0xffa7474b;
                float direction = above ? -density : density;
                float tip = yAt(above ? candle.high : candle.low, top, bottom) + 3 * direction;
                float half = density * (value < 10 ? 7f : 8.5f);
                float shoulder = 3 * density;
                tdBadge.reset();
                tdBadge.moveTo(x, tip);
                tdBadge.lineTo(x + shoulder, tip + 3 * direction);
                tdBadge.lineTo(x + half - density, tip + 3 * direction);
                tdBadge.lineTo(x + half, tip + 4 * direction);
                tdBadge.lineTo(x + half, tip + 16 * direction);
                tdBadge.lineTo(x + half - density, tip + 17 * direction);
                tdBadge.lineTo(x - half + density, tip + 17 * direction);
                tdBadge.lineTo(x - half, tip + 16 * direction);
                tdBadge.lineTo(x - half, tip + 4 * direction);
                tdBadge.lineTo(x - half + density, tip + 3 * direction);
                tdBadge.lineTo(x - shoulder, tip + 3 * direction);
                tdBadge.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(milestone ? fill : ui.surface);
                canvas.drawPath(tdBadge, paint);
                if (!milestone) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(color);
                    canvas.drawPath(tdBadge, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                paint.setColor(milestone ? Color.WHITE : color);
                canvas.drawText(Integer.toString(value), x, tip + 10 * direction + baseline, paint);
            }
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTextSize(ui.dp(10));
            canvas.restore();
        }

        private void drawSegment(Canvas canvas, Anchor first, Anchor last, float left, float top, float right, float bottom) {
            canvas.drawLine(timeX(first.time, left, right), yAt(first.price, top, bottom),
                    timeX(last.time, left, right), yAt(last.price, top, bottom), paint);
        }

        private void drawHandle(Canvas canvas, Anchor point, float left, float top, float right, float bottom) {
            float x = timeX(point.time, left, right), y = yAt(point.price, top, bottom);
            paint.setColor(ui.surface);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setColor(ui.accent);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1) * 1.5f);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private LineHit hitLine(float x, float y) {
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            if (x < left || x > right || y < top || y > bottom) return null;
            double nearest = ui.dp(14);
            LineHit hit = null;
            for (int i = lines.size() - 1; i >= 0; i--) {
                Segment line = lines.get(i);
                float ax = timeX(line.start.time, left, right), ay = yAt(line.start.price, top, bottom);
                float bx = timeX(line.end.time, left, right), by = yAt(line.end.price, top, bottom);
                double first = Math.hypot(x - ax, y - ay), last = Math.hypot(x - bx, y - by);
                if (i == selectedLine && Math.min(first, last) <= ui.dp(17)) {
                    return new LineHit(i, first <= last ? LinePart.START : LinePart.END);
                }
                double dx = bx - ax, dy = by - ay;
                double projection = ((x - ax) * dx + (y - ay) * dy) / Math.max(1, dx * dx + dy * dy);
                double fraction = Math.max(0, Math.min(1, projection));
                double distance = Math.hypot(x - ax - fraction * dx, y - ay - fraction * dy);
                if (distance < nearest) {
                    nearest = distance;
                    hit = new LineHit(i, LinePart.BODY);
                }
            }
            return hit;
        }

        private Segment moveLine(LineHit hit, float x, float y) {
            Segment original = lines.get(hit.index);
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            float dx = x - downX, dy = y - downY;
            if (hit.part == LinePart.START) {
                return new Segment(anchor(timeX(original.start.time, left, right) + dx,
                        yAt(original.start.price, top, bottom) + dy), original.end);
            }
            if (hit.part == LinePart.END) {
                return new Segment(original.start, anchor(timeX(original.end.time, left, right) + dx,
                        yAt(original.end.price, top, bottom) + dy));
            }
            long timeShift = Math.round(dx / (right - left) * screenSpan);
            double priceShift = -dy / (bottom - top) * (ceiling - floor);
            return new Segment(new Anchor(original.start.time + timeShift, original.start.price + priceShift),
                    new Anchor(original.end.time + timeShift, original.end.price + priceShift));
        }

        private void drawSeries(Canvas canvas, double[] values, int color, float left, float top,
                                float right, float bottom, double from, double to) {
            graph.reset();
            boolean active = false;
            for (int i = 0; i < values.length; i++) {
                if (!Double.isFinite(values[i])) { active = false; continue; }
                float x = xAt(points.get(i), left, right);
                float y = bottom - (bottom - top) * (float) ((values[i] - from) / (to - from));
                if (active) graph.lineTo(x, y); else graph.moveTo(x, y);
                active = true;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1) * 1.5f);
            paint.setColor(color);
            canvas.drawPath(graph, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawStudies(Canvas canvas, float left, float top, float right, float bottom) {
            int[] colors = {0xffb06a2f, 0xff536ed0, 0xffb83ecc};
            canvas.save();
            canvas.clipRect(left, top, right, bottom);
            for (int i = 0; i < colors.length; i++) {
                if ((studiesMask & 1) != 0) drawSeries(canvas, averages[i], colors[i], left, top, right, bottom, floor, ceiling);
                if ((studiesMask & 2) != 0) drawSeries(canvas, bands[i], colors[i], left, top, right, bottom, floor, ceiling);
            }
            canvas.restore();
            float next = pricePaneBottom();
            if ((studiesMask & 4) != 0) {
                double maximum = 0;
                for (MarketData.TrendPoint point : points) {
                    if (Double.isFinite(point.volume)) maximum = Math.max(maximum, point.volume);
                }
                drawPaneLabel(canvas, IslandLanguage.text(TrendActivity.this, "量能"), left, right, next);
                canvas.save();
                canvas.clipRect(left, next + ui.dp(14), right, next + ui.dp(45));
                if (maximum > 0) {
                    float half = candleHalfWidth(left, right);
                    for (MarketData.TrendPoint point : points) {
                        if (!Double.isFinite(point.volume) || point.volume <= 0) continue;
                        float x = xAt(point, left, right), base = next + ui.dp(45);
                        paint.setColor(DisplayOptions.changeColor(TrendActivity.this, point.close - point.open, ui.dark, ui.secondary));
                        paint.setAlpha(150);
                        canvas.drawRect(x - half, base - ui.dp(30) * (float) (point.volume / maximum), x + half, base, paint);
                    }
                }
                canvas.restore();
                next += ui.dp(46);
            }
            if ((studiesMask & 8) != 0) {
                double limit = 0.00000001;
                for (double[] line : macd) {
                    for (double value : line) if (Double.isFinite(value)) limit = Math.max(limit, Math.abs(value));
                }
                drawPaneLabel(canvas, "MACD", left, right, next);
                canvas.save();
                canvas.clipRect(left, next + ui.dp(14), right, next + ui.dp(45));
                float half = candleHalfWidth(left, right);
                float base = next + ui.dp(30);
                for (int i = 0; i < points.size(); i++) {
                    double delta = macd[0][i] - macd[1][i];
                    if (!Double.isFinite(delta)) continue;
                    float x = xAt(points.get(i), left, right), y = base - ui.dp(15) * (float)(delta / (limit * 2));
                    paint.setColor(DisplayOptions.changeColor(TrendActivity.this, delta, ui.dark, ui.secondary));
                    paint.setAlpha(150);
                    canvas.drawRect(x - half, Math.min(base, y), x + half, Math.max(base, y), paint);
                }
                for (int i = 0; i < macd.length; i++) {
                    drawSeries(canvas, macd[i], colors[i], left, next + ui.dp(14), right, next + ui.dp(45), -limit, limit);
                }
                canvas.restore();
            }
        }

        private void drawPaneLabel(Canvas canvas, String label, float left, float right, float top) {
            paint.setColor(ui.border);
            canvas.drawLine(left, top, right, top, paint);
            paint.setColor(ui.secondary);
            canvas.drawText(label, left, top + ui.dp(12), paint);
        }

        private int nearestIndex(float x) {
            int nearest = 0;
            float distance = Float.MAX_VALUE;
            float left = left(), right = right();
            for (int index = 0; index < points.size(); index++) {
                float delta = Math.abs(xAt(points.get(index), left, right) - x);
                if (delta < distance) { distance = delta; nearest = index; }
            }
            return nearest;
        }

        private void inspectCandle(float x, float y) {
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            int nearest = -1;
            float distance = Float.MAX_VALUE;
            for (int i = 0; i < points.size(); i++) {
                float center = xAt(points.get(i), left, right);
                float delta = Math.abs(center - x);
                if (center >= left && center <= right && delta < distance) {
                    nearest = i;
                    distance = delta;
                }
            }
            if (nearest < 0) return;
            cursorLevel = Math.max(0, Math.min(1, (y - top) / (bottom - top)));
            select(nearest);
        }

        private void tapChart(float x, float y) {
            cursorLevel = Float.NaN;
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            if (x >= left && x <= right && y >= top && y <= bottom) {
                int nearest = nearestIndex(x);
                MarketData.TrendPoint point = points.get(nearest);
                float px = xAt(point, left, right);
                boolean hit;
                if (candles) {
                    float half = candleHalfWidth(left, right);
                    hit = Math.abs(px - x) <= Math.min(half * 1.45f, Math.max(ui.dp(8), half))
                            && y >= yAt(point.high, top, bottom) - ui.dp(9)
                            && y <= yAt(point.low, top, bottom) + ui.dp(9);
                } else {
                    hit = Math.hypot(x - px, y - yAt(linePrice(nearest), top, bottom)) <= ui.dp(18);
                }
                if (hit) {
                    select(nearest == points.size() - 1 && (candles || point.time == lineTipTime()) ? -1 : nearest);
                    return;
                }
            }
            if (selected >= 0 || !atLatest()) resetViewport();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (points.size() < 2) return false;
            if (drawing && candles) return drawTouch(event);
            int action = event.getActionMasked();
            if (candles) {
                if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    removeCallbacks(beginInspection);
                    multiTouch = true;
                    scrubbing = false;
                    clearLineSelection();
                    select(-1);
                }
                pinch.onTouchEvent(event);
            }
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    lastX = downX;
                    dragging = scrubbing = multiTouch = false;
                    pressedLine = candles ? hitLine(downX, downY) : null;
                    if (candles && downX >= left() && downX <= right()
                            && downY >= priceTop() && downY <= priceBottom()) {
                        postDelayed(beginInspection, ViewConfiguration.getLongPressTimeout());
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (candles && pinch.isInProgress()) {
                        removeCallbacks(beginInspection);
                        scrubbing = false;
                        multiTouch = true;
                    }
                    if (multiTouch) return true;
                    if (scrubbing) {
                        inspectCandle(event.getX(), event.getY());
                        return true;
                    }
                    float dx = Math.abs(event.getX() - downX);
                    float dy = Math.abs(event.getY() - downY);
                    if (Math.hypot(dx, dy) > touchSlop) removeCallbacks(beginInspection);
                    if (pressedLine != null && (editedLine != null || Math.hypot(dx, dy) > touchSlop)) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                        editedLine = moveLine(pressedLine, event.getX(), event.getY());
                        if (selectedLine != pressedLine.index) selectLine(pressedLine.index);
                        if (selected >= 0) select(-1);
                        invalidate();
                        return true;
                    }
                    if (!dragging && dx > touchSlop && dx > dy) {
                        dragging = true;
                        clearLineSelection();
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging) {
                        if (candles) {
                            screenStart -= (event.getX() - lastX) / (right() - left()) * screenSpan;
                            viewportChanged();
                        } else select(nearestIndex(event.getX()));
                    }
                    lastX = event.getX();
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(beginInspection);
                    if (pressedLine != null && editedLine != null) {
                        lines.set(pressedLine.index, moveLine(pressedLine, event.getX(), event.getY()));
                        saveLines();
                    } else if (!dragging && !scrubbing && !multiTouch
                            && Math.hypot(event.getX() - downX, event.getY() - downY) <= touchSlop) {
                        if (pressedLine != null) {
                            selectLine(pressedLine.index);
                            select(-1);
                        } else {
                            clearLineSelection();
                            tapChart(event.getX(), event.getY());
                        }
                        performClick();
                    }
                    pressedLine = null;
                    editedLine = null;
                    invalidate();
                    scrubbing = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(beginInspection);
                    if (scrubbing) select(-1);
                    scrubbing = false;
                    clearLineSelection();
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                default: return true;
            }
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(beginInspection);
            super.onDetachedFromWindow();
        }

        private boolean drawTouch(MotionEvent event) {
            float x = event.getX(), y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (x < left() || x > right() || y < priceTop() || y > priceBottom()) return false;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    downX = x;
                    downY = y;
                    hadAnchor = startAnchor != null;
                    if (!hadAnchor) startAnchor = anchor(x, y);
                    preview = anchor(x, y);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    preview = anchor(x, y);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    if (startAnchor != null && (hadAnchor || Math.hypot(x - downX, y - downY) > touchSlop)) {
                        Anchor end = anchor(x, y);
                        if (startAnchor.time != end.time || startAnchor.price != end.price) {
                            lines.add(new Segment(startAnchor, end));
                            saveLines();
                            setDrawing(false);
                        }
                    }
                    getParent().requestDisallowInterceptTouchEvent(false);
                    performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    setDrawing(false);
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() { super.performClick(); return true; }

        @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (!points.isEmpty() && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                int current = selected < 0 ? points.size() - 1 : selected;
                int next = current + (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                select(Math.max(0, Math.min(points.size() - 1, next)));
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
    }
}
