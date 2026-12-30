package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.ScaleGestureDetector;
import android.widget.FrameLayout;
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
import java.util.Locale;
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
    private static final String CHART_THEME = "chart_theme";
    private static final long REFRESH_MS = 3_000;
    private static final long CANDLE_REFRESH_MS = 2_000;
    private static final int PRICE_BADGE_WIDTH = 70;
    private static final int TIME_AXIS_HEIGHT = 26;
    private static final int VOLUME_HEIGHT = 46;
    private static final int TD_STUDY = 1 << 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService quoteWorker = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable candleRefresh = this::refreshCandles;
    private final Runnable quoteRefresh = this::refreshQuote;
    private final Runnable clockTick = this::refreshCountdown;
    private final SharedPreferences.OnSharedPreferenceChangeListener quoteListener = (preferences, key) -> {
        if (MarketData.QUOTES_KEY.equals(key)) readQuote();
    };
    private MarketData data;
    private MarketData.Quote quote;
    private MarketData.Quote stockHeadline;
    private boolean resumed;
    private boolean refreshingQuote;
    private boolean reconnectingCandles;
    private boolean quoteStale;
    private SimpleDateFormat dates;
    private SimpleDateFormat longDates;
    private final TextView[] rangeControls = new TextView[MarketData.TrendRange.values().length];
    private MarketData.TrendRange range = MarketData.TrendRange.QUARTER_HOUR;
    // The plot, its time axis and drawings stay on range until the new bars arrive.
    private MarketData.TrendRange requestedRange;
    private Future<?> job;
    private final ExecutorService pageWorker = Executors.newSingleThreadExecutor();
    private Future<?> pageJob;
    private boolean historyExhausted;
    private long retryPageAt;
    private int generation;
    private String id;
    private IslandUi ui;
    private String chartSource;
    private boolean replaceHistory;
    private TextView title, source, summary, amount, dailyChange, startDate, endDate, retry;
    private ScrollView scroll;
    private LinearLayout column, assetHeading, candleReadout, periods;
    private TextView backControl, themeControl, drawControl, deleteLineControl;
    private boolean drawing;
    // Preserve the stored mask independently of the shortcut order.
    private enum Study {
        MA(1, "MA"), BOLL(2, "布林带"), TD(TD_STUDY, "TD"),
        VOL(4, "量能"), MACD(8, "MACD"), OI(32, "OI · 持仓量");

        final int flag;
        final String label;

        Study(int flag, String label) {
            this.flag = flag;
            this.label = label;
        }
    }
    private final TextView[] studyButtons = new TextView[Study.values().length];
    private View studyDivider, studyBorder;
    private final ExecutorService statsWorker = Executors.newSingleThreadExecutor();
    private final Runnable statsRefresh = this::refreshStats;
    private final java.util.Map<Long, Double> openInterest = new java.util.HashMap<>();
    private TextView funding;
    private volatile int statsGeneration;
    private int loadFailures;
    private final Runnable retryLoad = () -> { if (resumed && this.history == null) load(requestedRange); };
    private int studiesMask;
    private final TextView[] candleValues = new TextView[4];
    private final TextView[] candleLabels = new TextView[4];
    private CandleRange candleRange;
    private int liveColor, captionColor;
    private Context localized;
    private List<MarketData.TrendPoint> history;
    private ProgressBar progress;
    private View badge;
    private FrameLayout chartFrame, timeAxis;
    private LinearLayout latestBadge;
    private TextView latestPrice, candleCountdown, cursorTime;
    private Plot plot;

    static Intent intent(Context context, String id) {
        return new Intent(context, TrendActivity.class).putExtra(ASSET, id);
    }

    @Override protected void onCreate(Bundle state) {
        String theme = DisplayOptions.settings(this).getString(CHART_THEME, "system");
        ui = new IslandUi(this, "dark".equals(theme) || ("system".equals(theme) && DisplayOptions.dark(this)));
        Configuration language = new Configuration(getResources().getConfiguration());
        language.setLocale(IslandLanguage.locale(this));
        localized = createConfigurationContext(language);
        dates = new SimpleDateFormat("yyyy-MM-dd HH:mm", IslandLanguage.locale(this));
        longDates = new SimpleDateFormat("yyyy-MM-dd", IslandLanguage.locale(this));
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        data = new MarketData(this);
        id = getIntent().getStringExtra(ASSET);
        if (id == null || id.isEmpty()) {
            finish();
            return;
        }
        if (StockFeed.isStock(id) && !YahooEquities.supports(id)) {
            showStockSnapshot();
            return;
        }
        if (StockFeed.isStock(id)) {
            java.util.TimeZone exchange = java.util.TimeZone.getTimeZone(StockFeed.isHK(id) ? "Asia/Hong_Kong" : "America/New_York");
            dates.setTimeZone(exchange);
            longDates.setTimeZone(exchange);
        }
        readChartPreferences();
        if (state != null) range = readRange(state.getString("range",
                state.getBoolean("week") ? "FOUR_HOURS" : range.name()));
        setContentView(content());
        showAsset();
        requestedRange = range;
        applyChartTheme();
        load(range);
    }

    private void showStockSnapshot() {
        MarketData.Asset asset = new MarketData.Asset(id);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(asset.symbol + " · " + asset.label(this))
                .setMessage(IslandLanguage.text(this, "正在连接"))
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(ignored -> finish()).show();
        MarketData.Quote cached = data.cachedQuotes(Collections.singletonList(id)).get(id);
        if (cached != null) dialog.setMessage(stockText(cached));
        worker.execute(() -> {
            try {
                MarketData.Quote latest = new StockFeed(new BenefitClient(this)).quotes(Collections.singletonList(id)).get(id);
                if (latest != null && (cached == null || latest.supersedes(cached))) {
                    handler.post(() -> { if (dialog.isShowing()) dialog.setMessage(stockText(latest)); });
                    return;
                }
            } catch (java.io.IOException | org.json.JSONException ignored) { }
            if (cached == null) handler.post(() -> {
                if (dialog.isShowing()) dialog.setMessage(IslandLanguage.text(this, "暂无报价"));
            });
        });
    }

    private String stockText(MarketData.Quote value) {
        return value.priceLabel(id) + "   " + value.stockChange(this) + "\n"
                + (value.stockSource.isEmpty() ? "" : value.stockSource + "\n")
                + dates.format(new Date(value.tradedAt))
                + (value.stale() ? " · " + IslandLanguage.text(this, "数据暂未更新") : "");
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String next = intent.getStringExtra(ASSET);
        if (next == null || next.isEmpty() || next.equals(id)) return;
        setIntent(intent);
        if (StockFeed.isStock(id) || StockFeed.isStock(next)) {
            recreate();
            return;
        }
        id = next;
        quote = null;
        quoteStale = false;
        setChartVisible(false);
        readChartPreferences();
        styleStudies();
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
        restartStats();
        if (history == null && loadFailures > 0) handler.postDelayed(retryLoad, 3000);
        data.observe(quoteListener);
        readQuote();
        handler.post(quoteRefresh);
        if (history != null) handler.post(candleRefresh);
        if (latestBadge.isShown()) refreshCountdown();
        FloatingCardService.restoreFromActivity(this);
    }

    @Override protected void onPause() {
        resumed = false;
        statsGeneration++;
        handler.removeCallbacks(statsRefresh);
        handler.removeCallbacks(retryLoad);
        handler.removeCallbacks(quoteRefresh);
        handler.removeCallbacks(candleRefresh);
        handler.removeCallbacks(clockTick);
        data.stopObserving(quoteListener);
        super.onPause();
    }

    private MarketData.TrendRange readRange(String saved) {
        try { return MarketData.TrendRange.valueOf(saved); }
        catch (IllegalArgumentException ignored) { return MarketData.TrendRange.QUARTER_HOUR; }
    }

    private void readChartPreferences() {
        SharedPreferences prefs = DisplayOptions.settings(this);
        range = readRange(prefs.getString("chart_period/" + id,
                (StockFeed.isStock(id) ? MarketData.TrendRange.DAY : MarketData.TrendRange.QUARTER_HOUR).name()));
        studiesMask = prefs.getInt("chart_studies/" + id, prefs.getInt("candle_studies", 4));
        if (!MarketData.perpetual(id)) studiesMask &= ~32;
    }

    private void readQuote() {
        MarketData.Quote latest = data.cachedQuotes(Collections.singletonList(id)).get(id);
        if (quote != null && YahooEquities.publicSource(quote.stockSource)
                && (latest == null || !latest.supersedes(quote))) latest = quote;
        boolean stale = latest != null && latest.stale();
        boolean priceChanged = quote == null || latest == null
                ? quote != latest : quote.price != latest.price || !Objects.equals(quote.movement, latest.movement)
                        || !Objects.equals(quote.change, latest.change);
        boolean sourceChanged = quote != null && latest != null &&
                (!quote.stockSource.equals(latest.stockSource) || quote.delay != latest.delay || quote.closed != latest.closed);
        boolean changed = priceChanged || quoteStale != stale || sourceChanged
                || (StockFeed.isStock(id) && quote != null && latest != null && quote.tradedAt != latest.tradedAt);
        quote = latest;
        quoteStale = stale;
        if (changed && StockFeed.isStock(id)) updateSource();
        if (changed && history != null && plot.isShown()) {
            if (syncTrade()) showHistory(plot.selected < 0 ? -1 : plot.points.get(plot.selected).time, true);
            else {
                if (StockFeed.isStock(id)) plot.updateScale();
                plot.select(plot.selected);
            }
        }
    }

    private boolean syncTrade() {
        if (history.isEmpty() || quoteStale || quote == null || !quote.stockSource.equals(chartSource)) return false;
        int index = history.size() - 1;
        MarketData.TrendPoint last = history.get(index);
        MarketData.TrendPoint next = YahooEquities.applying(last, quote, range);
        if (last == next) return false;
        history.set(index, next);
        return true;
    }

    private List<MarketData.TrendPoint> loadStock(String asset, MarketData.TrendRange interval, int request, long yahooClose)
            throws java.io.IOException, JSONException {
        return YahooEquities.history(this, asset, interval, yahooClose, incoming -> {
            try { data.acceptStockQuote(asset, incoming); } catch (JSONException ignored) { }
            runOnUiThread(() -> {
                if (!current(request) || (quote != null && !incoming.supersedes(quote))) return;
                quote = incoming;
                quoteStale = incoming.stale();
                updateSource();
                if (history != null && plot.isShown()) {
                    plot.updateScale();
                    plot.select(plot.selected);
                }
            });
        }, provider -> runOnUiThread(() -> {
            if (!current(request)) return;
            if (history != null && !provider.equals(chartSource)) replaceHistory = true;
            chartSource = provider;
            updateSource();
        }));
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
            data.refreshQuotes(Collections.singletonList(asset));
            runOnUiThread(() -> {
                refreshingQuote = false;
                if (!resumed) return;
                readQuote();
                handler.removeCallbacks(quoteRefresh);
                handler.postDelayed(quoteRefresh, asset.equals(id) ? REFRESH_MS : 0);
            });
        });
    }

    // Measure at the preferred font scale, before TextView auto-sizes to fit the value.
    private static int textHeight(TextView text, int lines) {
        Paint.FontMetricsInt metrics = text.getPaint().getFontMetricsInt();
        int padding = text.getIncludeFontPadding()
                ? metrics.ascent - metrics.top + metrics.bottom - metrics.descent : 0;
        return text.getLineHeight() * lines + padding;
    }

    private ScrollView content() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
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

        LinearLayout header = ui.row();
        backControl = ui.button("", 16, this::finish);
        backControl.setContentDescription(IslandLanguage.text(this, "返回"));
        header.addView(backControl);
        assetHeading = ui.row();
        LinearLayout identity = ui.column();
        identity.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        title = ui.bold("", 18, ui.ink);
        title.setSingleLine(true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        identity.addView(title);
        source = ui.text("", 11, ui.secondary, false);
        if (StockFeed.isStock(id)) {
            // Quotes and candles can use different providers on intraday intervals.
            // Reserve the second line even when both use the same provider.
            source.setMaxLines(2);
            source.setHeight(textHeight(source, 2));
            source.setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        identity.addView(source);
        assetHeading.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(assetHeading, new LinearLayout.LayoutParams(0, -2, 1));
        themeControl = ui.button("", 19, this::toggleChartTheme);
        header.addView(themeControl);
        column.addView(header);

        LinearLayout quoteRow = ui.row();
        amount = ui.numeric("—", 31, ui.ink, true);
        amount.setMaxLines(1);
        amount.setIncludeFontPadding(false);
        amount.setHeight(textHeight(amount, 1));
        amount.setAutoSizeTextTypeUniformWithConfiguration(13, 31, 1, TypedValue.COMPLEX_UNIT_SP);
        quoteRow.addView(amount, new LinearLayout.LayoutParams(0, -2, 1));
        dailyChange = ui.numeric("", 13, ui.secondary, true);
        dailyChange.setMaxLines(1);
        dailyChange.setPadding(ui.dp(9), ui.dp(4), ui.dp(9), ui.dp(4));
        dailyChange.setVisibility(View.GONE);
        quoteRow.addView(dailyChange);
        ui.add(column, quoteRow, 7);
        funding = ui.numeric("", 12, ui.secondary, false);
        column.addView(funding);

        LinearLayout tools = ui.row();
        summary = ui.numeric("", 12, ui.secondary, false);
        summary.setMaxLines(2);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setHeight(Math.max(ui.dp(44), textHeight(summary, 2)));
        summary.setCompoundDrawablePadding(ui.dp(5));
        summary.setAutoSizeTextTypeUniformWithConfiguration(9, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        tools.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        drawControl = ui.button(IslandLanguage.text(this, "画线"), 12, () -> setDrawing(!drawing));
        tools.addView(drawControl);
        deleteLineControl = ui.button("", 12, () -> plot.deleteSelectedLine());
        deleteLineControl.setContentDescription(IslandLanguage.text(this, "删除趋势线"));
        deleteLineControl.setVisibility(View.GONE);
        tools.addView(deleteLineControl);
        column.addView(tools);

        periods = ui.row();
        periods.setPadding(ui.dp(3), 0, ui.dp(3), 0);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = ui.button(IslandLanguage.text(this, option.title), 12, () -> {
                if (option != requestedRange) {
                    DisplayOptions.settings(this).edit().putString("chart_period/" + id, option.name()).apply();
                    load(option);
                } else if (retry.getVisibility() == View.VISIBLE) load(option);
            });
            control.setPadding(ui.dp(2), 0, ui.dp(2), 0);
            control.setMinWidth(0);
            control.setMaxLines(1);
            control.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            rangeControls[option.ordinal()] = control;
            periods.addView(control, new LinearLayout.LayoutParams(0, ui.dp(40), 1));
        }
        ui.add(column, periods, 3);

        candleReadout = createCandleReadout();
        candleReadout.setVisibility(View.INVISIBLE);
        ui.add(column, candleReadout, 10);

        // Overlays do not participate in the vertical measurement of the header.
        FrameLayout chartSlot = new FrameLayout(this);
        chartFrame = new FrameLayout(this);
        plot = new Plot();
        chartFrame.addView(plot, new FrameLayout.LayoutParams(-1, -1));
        latestBadge = ui.column();
        latestBadge.setGravity(Gravity.CENTER);
        latestBadge.setPadding(ui.dp(3), 0, ui.dp(3), 0);
        latestPrice = ui.numeric("", 12, ui.ink, true);
        latestPrice.setMaxLines(1);
        latestPrice.setIncludeFontPadding(false);
        latestPrice.setGravity(Gravity.CENTER);
        latestPrice.setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, TypedValue.COMPLEX_UNIT_SP);
        latestBadge.addView(latestPrice, new LinearLayout.LayoutParams(-1, ui.dp(16)));
        candleCountdown = ui.numeric("", 10, ui.secondary, false);
        candleCountdown.setMaxLines(1);
        candleCountdown.setIncludeFontPadding(false);
        candleCountdown.setAutoSizeTextTypeUniformWithConfiguration(8, 10, 1, TypedValue.COMPLEX_UNIT_SP);
        candleCountdown.setGravity(Gravity.CENTER);
        latestBadge.addView(candleCountdown, new LinearLayout.LayoutParams(-1, ui.dp(14)));
        FrameLayout.LayoutParams priceBadge = new FrameLayout.LayoutParams(ui.dp(PRICE_BADGE_WIDTH), ui.dp(34), Gravity.TOP | Gravity.END);
        priceBadge.setMarginEnd(ui.dp(5));
        // Measure the badge in the first layout, even before the first trade.
        // A GONE child made visible during Plot.onSizeChanged can have zero bounds.
        chartFrame.addView(latestBadge, priceBadge);
        latestBadge.setVisibility(View.INVISIBLE);
        // The time scale belongs to the price pane. The cursor uses the same row.
        timeAxis = new FrameLayout(this);
        timeAxis.setPadding(0, ui.dp(4), 0, 0);
        LinearLayout datesRow = ui.row();
        datesRow.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        startDate = ui.numeric("", 11, ui.secondary, false);
        endDate = ui.numeric("", 11, ui.secondary, false);
        startDate.setSingleLine(true);
        endDate.setSingleLine(true);
        startDate.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP);
        endDate.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP);
        endDate.setGravity(Gravity.END);
        datesRow.addView(startDate, new LinearLayout.LayoutParams(0, -2, 1));
        datesRow.addView(endDate, new LinearLayout.LayoutParams(0, -2, 1));
        timeAxis.addView(datesRow, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        cursorTime = ui.numeric("", 10, ui.ink, true);
        cursorTime.setGravity(Gravity.CENTER);
        cursorTime.setSingleLine(true);
        cursorTime.setAutoSizeTextTypeUniformWithConfiguration(9, 10, 1, TypedValue.COMPLEX_UNIT_SP);
        cursorTime.setVisibility(View.GONE);
        timeAxis.addView(cursorTime, new FrameLayout.LayoutParams(ui.dp(124), ui.dp(18), Gravity.CENTER_VERTICAL | Gravity.LEFT));
        chartFrame.addView(timeAxis, new FrameLayout.LayoutParams(-1, ui.dp(TIME_AXIS_HEIGHT), Gravity.BOTTOM));
        chartFrame.setVisibility(View.INVISIBLE);
        chartSlot.addView(chartFrame, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(this);
        chartSlot.addView(progress, new FrameLayout.LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
        retry = ui.button(IslandLanguage.text(this, "重试"), 14, () -> load(requestedRange));
        retry.setVisibility(View.GONE);
        chartSlot.addView(retry, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        column.addView(chartSlot, new LinearLayout.LayoutParams(-1, 0, 1));
        for (int index = 0; index < column.getChildCount(); index++) {
            View row = column.getChildAt(index);
            if (row == chartSlot) continue;
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) row.getLayoutParams();
            params.leftMargin = params.rightMargin = ui.dp(row == header ? 4 : 14);
            row.setLayoutParams(params);
        }
        studyBorder = new View(this);
        column.addView(studyBorder, new LinearLayout.LayoutParams(-1, ui.dp(1)));
        column.addView(createStudyBar(), new LinearLayout.LayoutParams(-1, ui.dp(44)));
        return scroll;
    }

    private LinearLayout createCandleReadout() {
        LinearLayout readout = ui.column();
        LinearLayout labels = ui.row(), values = ui.row(), bounds = ui.row();
        readout.addView(labels);
        readout.addView(values);
        readout.setPadding(0, 0, 0, ui.dp(5));
        int[] fields = {R.string.trend_open, R.string.trend_low, R.string.trend_high, R.string.trend_close};
        for (int i = 0; i < fields.length; i++) {
            int alignment = i < 2 ? Gravity.START : Gravity.END;
            TextView label = ui.text(localized.getString(fields[i]), 11, ui.secondary, false);
            label.setGravity(alignment);
            label.setMaxLines(1);
            label.setHeight(textHeight(label, 1));
            label.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP);
            candleLabels[i] = label;
            TextView value = ui.numeric("", 13, ui.ink, true);
            value.setGravity(alignment);
            value.setMaxLines(1);
            value.setHeight(textHeight(value, 1));
            value.setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            value.setPadding(i == 3 ? ui.dp(4) : 0, 0, i == 0 ? ui.dp(4) : 0, 0);
            values.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
            candleValues[i] = value;
        }
        candleRange = new CandleRange();
        bounds.addView(candleLabels[1]);
        bounds.addView(candleRange, new LinearLayout.LayoutParams(0, ui.dp(14), 1));
        bounds.addView(candleLabels[2]);
        labels.addView(candleLabels[0], new LinearLayout.LayoutParams(0, -2, 1));
        labels.addView(bounds, new LinearLayout.LayoutParams(0, -2, 2));
        labels.addView(candleLabels[3], new LinearLayout.LayoutParams(0, -2, 1));
        return readout;
    }

    /** Price location within the displayed candle. The thin tick marks the open. */
    private final class CandleRange extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float open, close;
        private int color;

        CandleRange() {
            super(TrendActivity.this);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void update(MarketData.TrendPoint point, int tone) {
            double span = point.high - point.low;
            open = span > 0 ? (float) ((point.open - point.low) / span) : .5f;
            close = span > 0 ? (float) ((point.close - point.low) / span) : .5f;
            color = tone;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float left = ui.dp(10), width = getWidth() - 2 * left, y = getHeight() / 2f;
            if (width < ui.dp(12)) return;
            float from = left + width * open, to = left + width * close;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(ui.dp(3));
            paint.setColor(ui.border);
            canvas.drawLine(left, y, left + width, y, paint);
            paint.setColor(color);
            canvas.drawLine(from, y, to, y, paint);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(ui.secondary);
            canvas.drawLine(from, y - ui.dp(3), from, y + ui.dp(3), paint);
            paint.setColor(chartBackground());
            canvas.drawCircle(to, y, ui.dp(5), paint);
            paint.setColor(color);
            canvas.drawCircle(to, y, ui.dp(3), paint);
        }
    }

    private void applyChartPadding(int left, int top, int right, int bottom) {
        column.setPadding(left, ui.dp(3) + top, right, ui.dp(5) + bottom);
    }

    private void toggleChartTheme() {
        boolean dark = !ui.dark;
        DisplayOptions.settings(this).edit().putString(CHART_THEME, dark ? "dark" : "light").apply();
        ui = new IslandUi(this, dark);
        setTheme(dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        applyChartTheme();
    }

    private int chartBackground() { return ui.dark ? ui.paper : ui.surface; }

    private void applyChartTheme() {
        scroll.setBackgroundColor(chartBackground());
        plot.applyPalette();
        title.setTextColor(ui.ink);
        amount.setTextColor(ui.ink);
        latestPrice.setTextColor(chartBackground());
        candleCountdown.setTextColor(chartBackground());
        cursorTime.setTextColor(chartBackground());
        cursorTime.setBackground(ui.background(ui.ink, 5, Color.TRANSPARENT));
        for (TextView label : new TextView[]{source, summary, startDate, endDate}) label.setTextColor(ui.secondary);
        for (TextView label : candleLabels) label.setTextColor(ui.secondary);
        for (TextView value : candleValues) value.setTextColor(ui.ink);
        themeControl.setContentDescription(IslandLanguage.text(this, ui.dark ? "切换浅色图表" : "切换深色图表"));
        styleTools();
        retry.setBackground(ui.interactive(ui.tint, 10, Color.TRANSPARENT));
        retry.setTextColor(ui.accent);
        periods.setBackground(ui.background(ui.dark ? ui.surface : ui.paper, 12, Color.TRANSPARENT));
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            styleSelector(rangeControls[option.ordinal()], option == requestedRange);
        }
        if (history != null && !plot.points.isEmpty()) plot.select(plot.selected);
        getWindow().getDecorView().setSystemUiVisibility(ui.dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        plot.invalidate();
    }

    private void showAsset() {
        MarketData.Asset asset = new MarketData.Asset(id);
        if (badge != null) assetHeading.removeView(badge);
        badge = ui.coin(asset, 32);
        assetHeading.addView(badge, 0);
        title.setText(asset.symbol);
        updateSource();
    }

    private void updateSource() {
        stockHeadline = YahooEquities.headlineQuote(quote);
        if (PersonalEquities.supports(this, id)) {
            source.setText(PersonalEquities.SOURCE + " · USD · ET");
        } else if (YahooEquities.supports(id)) {
            String suffix = (StockFeed.isHK(id) ? " · HKD · HKT" : " · USD · ET")
                    + " · " + IslandLanguage.text(this, "可能延迟");
            String attribution = YahooEquities.sourceLabel(stockHeadline, chartSource, MarketData.source(id),
                    IslandLanguage.text(this, "报价"), IslandLanguage.text(this, "K 线"), suffix);
            if (!attribution.contentEquals(source.getText())) source.setText(attribution);
            // A slow or failed chart request should not blank a valid watchlist quote.
            if (history == null && stockHeadline != null) {
                String price = stockHeadline.priceLabel(id);
                if (!price.contentEquals(amount.getText())) amount.setText(price);
                updateChange();
            }
        } else {
            source.setText(MarketData.source(id));
        }
    }

    private void restartStats() {
        statsGeneration++;
        handler.removeCallbacks(statsRefresh);
        funding.setVisibility(MarketData.perpetual(id) ? View.VISIBLE : View.GONE);
        funding.setText(IslandLanguage.text(this, "资金费率") + "  —");
        if (resumed && MarketData.perpetual(id)) handler.post(statsRefresh);
    }

    private void refreshStats() {
        int current = statsGeneration;
        String asset = id;
        MarketData.TrendRange period = requestedRange;
        statsWorker.submit(() -> {
            if (current != statsGeneration) return;
            java.util.Map<Long, Double> values = new java.util.TreeMap<>();
            String rate = "—";
            try {
                org.json.JSONObject stats = MarketData.statistics(asset, period);
                double value = stats.optDouble("funding");
                if (Double.isFinite(value)) rate = String.format(java.util.Locale.US, "%.4f%%", value * 100);
                org.json.JSONArray points = stats.getJSONArray("oi");
                long origin = period == MarketData.TrendRange.WEEK ? 345600000L : 0;
                for (int i = 0; i < points.length(); i++) {
                    org.json.JSONArray pair = points.getJSONArray(i);
                    long t = pair.getLong(0);
                    double oi = pair.getDouble(1);
                    if (t <= 0 || t > System.currentTimeMillis()+5000 || !Double.isFinite(oi) || oi < 0) continue;
                    values.put((t-origin)/period.duration*period.duration+origin+period.duration-1, oi);
                }
            } catch (java.io.IOException | org.json.JSONException ignored) { }
            String label = rate;
            runOnUiThread(() -> {
                if (!resumed || current != statsGeneration) return;
                funding.setText(IslandLanguage.text(this, "资金费率") + "  " + label);
                openInterest.putAll(values);
                if ((studiesMask & 32) != 0) plot.invalidate();
                handler.postDelayed(statsRefresh, 30000);
            });
        });
    }

    private LinearLayout createStudyBar() {
        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        for (Study study : Study.values()) {
            if (study == Study.VOL) {
                studyDivider = new View(this);
                LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(ui.dp(1), ui.dp(15));
                divider.leftMargin = divider.rightMargin = ui.dp(5);
                bar.addView(studyDivider, divider);
            }
            TextView button = ui.button(study.name(), 13, () -> toggleStudy(study));
            button.setContentDescription(IslandLanguage.text(this, study.label));
            button.setPadding(0, 0, 0, 0);
            button.setMinWidth(0);
            button.setMaxLines(1);
            button.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            bar.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
            studyButtons[study.ordinal()] = button;
        }
        return bar;
    }

    private void toggleStudy(Study study) {
        studiesMask ^= study.flag;
        if ((studiesMask & study.flag) != 0) {
            if (study == Study.MA) studiesMask &= ~Study.BOLL.flag;
            if (study == Study.BOLL) studiesMask &= ~Study.MA.flag;
        }
        DisplayOptions.settings(this).edit().putInt("chart_studies/" + id, studiesMask).apply();
        styleStudies();
        if (history != null && !plot.points.isEmpty()) {
            if (study == Study.TD) plot.updateTD();
            plot.updateScale();
            plot.select(plot.selected);
        }
    }

    private void styleStudies() {
        studyBorder.setBackgroundColor(ui.border);
        studyDivider.setBackgroundColor(ui.border);
        for (Study study : Study.values()) {
            TextView button = studyButtons[study.ordinal()];
            boolean active = (studiesMask & study.flag) != 0;
            button.setVisibility(study == Study.OI && !MarketData.perpetual(id) ? View.GONE : View.VISIBLE);
            button.setSelected(active);
            button.setTextColor(active ? ui.accent : ui.secondary);
            button.setBackground(ui.interactive(Color.TRANSPARENT, 6, Color.TRANSPARENT));
            button.setForeground(active ? new InsetDrawable(ui.background(ui.accent, 2, Color.TRANSPARENT),
                    ui.dp(10), ui.dp(41), ui.dp(10), 0) : null);
        }
        // Let the page scroll on short displays instead of collapsing the price chart.
        int panes = Integer.bitCount(studiesMask & (Study.VOL.flag | Study.OI.flag | Study.MACD.flag));
        chartFrame.setMinimumHeight(ui.dp(240 + 54 * Math.max(0, panes - 1)));
    }

    private void styleTools() {
        Path back = new Path();
        back.moveTo(15, 5);
        back.lineTo(8, 12);
        back.lineTo(15, 19);
        toolIcon(backControl, back, 22, ui.ink, false);

        Path theme = new Path();
        if (ui.dark) {
            theme.addCircle(12, 12, 4.5f, Path.Direction.CW);
            for (int ray = 0; ray < 8; ray++) {
                double angle = ray * Math.PI / 4;
                float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
                theme.moveTo(12 + x * 8, 12 + y * 8);
                theme.lineTo(12 + x * 10, 12 + y * 10);
            }
        } else {
            theme.moveTo(9, 3);
            theme.cubicTo(6, 11, 13, 18, 21, 15);
            theme.cubicTo(18, 24, 4, 23, 3, 13);
            theme.quadTo(2.5f, 6, 9, 3);
        }
        toolIcon(themeControl, theme, 20, ui.ink, false);

        styleStudies();

        Path remove = new Path();
        remove.moveTo(4, 6);
        remove.lineTo(20, 6);
        remove.moveTo(9, 3);
        remove.lineTo(15, 3);
        remove.moveTo(6, 6);
        remove.lineTo(7, 20);
        remove.lineTo(17, 20);
        remove.lineTo(18, 6);
        remove.moveTo(10, 10);
        remove.lineTo(10, 16);
        remove.moveTo(14, 10);
        remove.lineTo(14, 16);
        toolIcon(deleteLineControl, remove, 18, ui.dark ? 0xffff718a : 0xffc63755, false);
        styleDrawing();
    }

    private void styleDrawing() {
        Path line = new Path();
        line.addCircle(5, 19, 2.5f, Path.Direction.CW);
        line.addCircle(19, 5, 2.5f, Path.Direction.CW);
        line.moveTo(7, 17);
        line.lineTo(17, 7);
        toolIcon(drawControl, line, 17, drawing ? ui.accent : ui.ink, drawing);
    }

    private void toolIcon(TextView button, Path path, int size, int color, boolean active) {
        ShapeDrawable icon = new ShapeDrawable(new PathShape(path, 24, 24));
        Paint stroke = icon.getPaint();
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeWidth(2);
        stroke.setColor(color);
        icon.setIntrinsicWidth(ui.dp(size));
        icon.setIntrinsicHeight(ui.dp(size));
        Configuration config = getResources().getConfiguration();
        boolean labeled = button == drawControl;
        boolean compact = config.screenWidthDp < 330 * config.fontScale;
        if (labeled) {
            String label = IslandLanguage.text(this, active ? "正在画线" : "画线");
            button.setContentDescription(label);
            button.setText(compact ? "" : label);
            button.setSingleLine(true);
        }
        int pad = labeled && !compact ? 11 : (44 - size) / 2;
        button.setCompoundDrawablePadding(ui.dp(labeled && !compact ? 5 : 0));
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        button.setSelected(active);
        button.setTextColor(color);
        if (labeled) {
            int fill = active ? ui.tint : ui.dark ? ui.surface : ui.paper;
            button.setBackground(new InsetDrawable(ui.interactive(fill, 9, Color.TRANSPARENT),
                    ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6)));
        } else {
            button.setBackground(ui.interactive(Color.TRANSPARENT, 22, Color.TRANSPARENT));
        }
        button.setMinHeight(ui.dp(44));
        button.setPadding(ui.dp(pad), 0, ui.dp(pad), 0);
        if (compact || !labeled) button.setTooltipText(button.getContentDescription());
    }

    private void setDrawing(boolean enabled) {
        drawing = enabled;
        styleDrawing();
        if (plot != null) {
            plot.removeCallbacks(plot.beginInspection);
            plot.startAnchor = null;
            plot.preview = null;
            plot.clearLineSelection();
            if (enabled) plot.select(-1);
            plot.invalidate();
        }
    }

    private void styleSelector(TextView control, boolean selected) {
        control.setSelected(selected);
        control.setTextColor(selected ? chartBackground() : ui.secondary);
        control.setBackground(new InsetDrawable(ui.interactive(selected ? ui.accent : Color.TRANSPARENT, 9, Color.TRANSPARENT),
                0, ui.dp(3), 0, ui.dp(3)));
    }

    private void load(MarketData.TrendRange next) {
        handler.removeCallbacks(retryLoad);
        if (requestedRange != next) loadFailures = 0;
        requestedRange = next;
        openInterest.clear();
        restartStats();
        boolean switching = chartFrame.getVisibility() == View.VISIBLE;
        if (!switching) chartSource = null;
        replaceHistory = false;
        reconnectingCandles = false;
        setDrawing(false);
        if (switching && plot.selected >= 0) plot.select(-1);
        history = null;
        if (pageJob != null) pageJob.cancel(true);
        pageJob = null;
        historyExhausted = false;
        retryPageAt = 0;
        handler.removeCallbacks(candleRefresh);
        int request = ++generation;
        if (job != null) job.cancel(true);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = rangeControls[option.ordinal()];
            boolean selected = option == next;
            styleSelector(control, selected);
        }
        if (switching) {
            chartFrame.setAlpha(.45f);
            candleReadout.setAlpha(.45f);
            drawControl.setEnabled(false);
            latestBadge.setVisibility(View.INVISIBLE);
            handler.removeCallbacks(clockTick);
        } else {
            summary.setText(IslandLanguage.text(this, "正在加载走势…"));
            setCaptionDot(Color.TRANSPARENT);
            amount.setText("—");
            dailyChange.setVisibility(View.GONE);
            updateSource();
            setChartVisible(false);
        }
        progress.setContentDescription(IslandLanguage.text(this, "正在加载走势…") + " " + IslandLanguage.text(this, next.title));
        progress.setVisibility(View.VISIBLE);
        retry.setVisibility(View.GONE);
        String asset = id;
        job = worker.submit(() -> {
            try {
                List<MarketData.TrendPoint> points = StockFeed.isStock(asset)
                        ? loadStock(asset, next, request, 0) : MarketData.trend(asset, next);
                runOnUiThread(() -> { if (current(request)) render(points); });
            } catch (Exception failure) {
                runOnUiThread(() -> { if (current(request)) showError(IslandLanguage.text(this,
                        PersonalEquities.supports(this, asset) ? "IEX 暂无 K 线，请检查行情授权或切换周期。" : "暂时无法加载走势")); });
            }
        });
    }

    private boolean current(int request) { return request == generation && !isFinishing() && !isDestroyed(); }

    private void showError(String message) {
        setChartVisible(false);
        chartSource = null;
        updateSource();
        if (stockHeadline == null) {
            amount.setText("—");
            dailyChange.setVisibility(View.GONE);
        }
        progress.setVisibility(View.GONE);
        setCaptionDot(Color.TRANSPARENT);
        summary.setText(message);
        retry.setVisibility(View.VISIBLE);
        if (!StockFeed.isStock(id)) {
            loadFailures = Math.min(loadFailures + 1, 5);
            handler.removeCallbacks(retryLoad);
            if (resumed) handler.postDelayed(retryLoad, 3000L << (loadFailures - 1));
        }
    }

    private void render(List<MarketData.TrendPoint> points) {
        loadFailures = 0;
        range = requestedRange;
        history = points;
        showHistory(-1, false);
        if (resumed) handler.postDelayed(candleRefresh, StockFeed.isStock(id) ? 30_000 : CANDLE_REFRESH_MS);
    }

    private void loadEarlier() {
        if (!resumed || history == null || history.isEmpty() || StockFeed.isStock(id)
                || pageJob != null || historyExhausted || android.os.SystemClock.elapsedRealtime() < retryPageAt) return;
        final String asset = id;
        final MarketData.TrendRange period = range;
        final int request = generation;
        final long edge = history.get(0).time;
        pageJob = pageWorker.submit(() -> {
            try {
                List<MarketData.TrendPoint> page = MarketData.trendPage(asset, period, 0, edge);
                runOnUiThread(() -> {
                    if (!current(request)) return;
                    pageJob = null;
                    if (history.isEmpty() || history.get(0).time != edge) return;
                    if (page.isEmpty()) {
                        historyExhausted = true;
                        return;
                    }
                    // Prepend to the current list so live changes during the request survive.
                    long selectedTime = plot.selected < 0 ? -1 : plot.points.get(plot.selected).time;
                    history.addAll(0, page);
                    showHistory(selectedTime, true);
                });
            } catch (java.io.IOException | JSONException failure) {
                runOnUiThread(() -> {
                    if (!current(request)) return;
                    pageJob = null;
                    retryPageAt = android.os.SystemClock.elapsedRealtime() + 2_000;
                });
            }
        });
    }

    private void refreshCandles() {
        if (!resumed || history == null) return;
        String asset = id;
        MarketData.TrendRange refreshRange = range;
        int request = generation;
        long latestClose = history.isEmpty() ? 0 : history.get(history.size() - 1).time;
        long yahooClose = YahooEquities.SOURCE.equals(chartSource) ? latestClose : 0;
        job = worker.submit(() -> {
            List<MarketData.TrendPoint> recent;
            try {
                recent = StockFeed.isStock(asset) ? loadStock(asset, refreshRange, request, yahooClose)
                        : MarketData.trend(asset, refreshRange, latestClose);
            } catch (Exception failure) {
                recent = Collections.emptyList();
            }
            List<MarketData.TrendPoint> received = recent;
            runOnUiThread(() -> {
                if (!current(request) || !resumed) return;
                boolean connectionChanged = reconnectingCandles != received.isEmpty();
                reconnectingCandles = received.isEmpty();
                if (!received.isEmpty()) {
                    TreeMap<Long, MarketData.TrendPoint> merged = new TreeMap<>();
                    if (!replaceHistory) for (MarketData.TrendPoint point : history) merged.put(point.time, point);
                    boolean updated = replaceHistory;
                    replaceHistory = false;
                    for (MarketData.TrendPoint point : received) {
                        MarketData.TrendPoint previous = merged.get(point.time);
                        if (previous == null || previous.close != point.close || previous.open != point.open
                                || previous.low != point.low || previous.high != point.high
                                || Double.compare(previous.volume, point.volume) != 0) {
                            merged.put(point.time, point);
                            updated = true;
                        }
                    }
                    while (StockFeed.isStock(asset) && merged.size() > refreshRange.stockLimit()) {
                        merged.pollFirstEntry();
                        updated = true;
                    }
                    if (updated) {
                        long selectedTime = plot.selected < 0 ? -1 : plot.points.get(plot.selected).time;
                        history = new ArrayList<>(merged.values());
                        showHistory(selectedTime, true);
                    } else if (connectionChanged && plot.isShown()) {
                        updateLiveQuote();
                    }
                } else if (connectionChanged && plot.isShown()) {
                    updateLiveQuote();
                }
                handler.removeCallbacks(candleRefresh);
                handler.postDelayed(candleRefresh, StockFeed.isStock(id) ? 30_000 : CANDLE_REFRESH_MS);
            });
        });
    }

    private void showHistory(long selectedTime, boolean preserveViewport) {
        syncTrade();
        List<MarketData.TrendPoint> points = new ArrayList<>();
        for (MarketData.TrendPoint point : history) if (point.hasCandle()) points.add(point);
        if (points.size() < 2) {
            showError(PersonalEquities.supports(this, id) ? IslandLanguage.text(this, "IEX 暂无 K 线，请检查行情授权或切换周期。")
                    : localized.getString(R.string.trend_candles_insufficient));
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
        plot.updateDates();
        setChartVisible(true);
    }

    private void setCaptionDot(int color) {
        if (captionColor == color) return;
        captionColor = color;
        GradientDrawable dot = null;
        if (color != Color.TRANSPARENT) {
            dot = ui.background(color, 3, Color.TRANSPARENT);
            dot.setSize(ui.dp(6), ui.dp(6));
        }
        summary.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
    }

    // A quote is a reference level. Never overwrite the OHLC of another provider.
    private double referencePrice(MarketData.TrendPoint latest) {
        return stockHeadline == null ? latest.close : stockHeadline.price;
    }

    private void updateLiveQuote() {
        MarketData.TrendPoint latest = plot.points.get(plot.points.size() - 1);
        boolean live = latest.time > System.currentTimeMillis();
        double reference = referencePrice(latest);
        String price = format(reference);
        if (!price.contentEquals(amount.getText())) amount.setText(price);
        int color = DisplayOptions.changeColor(this, reference - latest.open, ui.dark, ui.ink);
        if (liveColor != color) {
            liveColor = color;
            latestBadge.setBackground(ui.background(liveColor, 6, Color.TRANSPARENT));
        }

        updateChange();

        if (plot.selected < 0) {
            boolean reconnecting = reconnectingCandles || !MarketData.isOnline(this);
            setCaptionDot(reconnecting ? 0xffdc912c : live ? ui.accent : ui.secondary);
            String caption = reconnecting
                    ? IslandLanguage.text(this, "正在重连")
                    : stockHeadline != null ? IslandLanguage.text(this, stockHeadline.closed ? "最近收盘" : "最新成交价")
                        + " · " + dates.format(new Date(stockHeadline.tradedAt))
                    : live ? IslandLanguage.text(this, "最新成交价")
                    : IslandLanguage.text(this, "最近收盘") + " · " + pointDate(latest.time);
            if (!caption.contentEquals(summary.getText())) summary.setText(caption);
        }
    }

    private void updateChange() {
        boolean hasChange = quote != null && !quoteStale && quote.change != null;
        dailyChange.setVisibility(hasChange ? View.VISIBLE : View.GONE);
        String change = hasChange ? (StockFeed.isStock(id) ? quote.stockChange(this) : quote.changeLabel()) : "";
        if (!change.contentEquals(dailyChange.getText())) dailyChange.setText(change);
        int changeColor = hasChange ? DisplayOptions.changeColor(this, quote.change, ui.dark, ui.secondary) : ui.secondary;
        if (changeColor != dailyChange.getCurrentTextColor() || dailyChange.getBackground() == null) {
            dailyChange.setTextColor(changeColor);
            dailyChange.setBackground(ui.chip(changeColor));
        }
    }

    private void readPoint(MarketData.TrendPoint point, boolean selected) {
        updateLiveQuote();
        boolean open = point.time > System.currentTimeMillis();
        candleLabels[3].setText(open ? IslandLanguage.text(this, "最新") : localized.getString(R.string.trend_close));
        if (selected) {
            setCaptionDot(Color.TRANSPARENT);
            double change = (point.close / point.open - 1) * 100;
            String volume = Double.isFinite(point.volume) && point.volume >= 0
                    ? java.text.NumberFormat.getNumberInstance(IslandLanguage.locale(this)).format(point.volume) : "—";
            summary.setText(IslandLanguage.text(this, "涨跌") + " "
                    + String.format(IslandLanguage.locale(this), "%+.2f%%", change)
                    + "\n" + IslandLanguage.text(this, "量能") + " " + volume);
        }
        int tone = DisplayOptions.changeColor(this, point.close - point.open, ui.dark, ui.ink);
        candleRange.update(point, tone);
        candleValues[3].setTextColor(tone);
        double[] values = {point.open, point.low, point.high, point.close};
        for (int i = 0; i < values.length; i++) {
            String label = new MarketData.Quote(values[i], null, 0).amountLabel();
            if (!label.contentEquals(candleValues[i].getText())) candleValues[i].setText(label);
        }
    }

    private void setChartVisible(boolean visible) {
        int state = visible ? View.VISIBLE : View.INVISIBLE;
        chartFrame.setAlpha(1f);
        candleReadout.setAlpha(1f);
        boolean firstLayout = visible && chartFrame.getVisibility() != View.VISIBLE;
        chartFrame.setVisibility(state);
        if (visible) {
            plot.positionLatestBadge();
            if (firstLayout) chartFrame.post(plot::positionLatestBadge);
        } else {
            latestBadge.setVisibility(View.INVISIBLE);
            cursorTime.setVisibility(View.GONE);
            handler.removeCallbacks(clockTick);
        }
        drawControl.setEnabled(visible);
        if (!visible) plot.clearLineSelection();
        candleReadout.setVisibility(state);
    }

    static String closeCountdown(long closeTime, long now) {
        long remaining = closeTime - now;
        if (remaining <= 0) return null;
        long seconds = (remaining + 999) / 1000;
        String clock = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60);
        return seconds >= 3600 ? String.format(Locale.ROOT, "%02d:", seconds / 3600) + clock : clock;
    }

    private void refreshCountdown() {
        handler.removeCallbacks(clockTick);
        if (plot.points.isEmpty() || !latestBadge.isShown()) return;
        long now = System.currentTimeMillis();
        MarketData.TrendPoint latest = plot.points.get(plot.points.size() - 1);
        String countdown = closeCountdown(latest.time, now);
        candleCountdown.setVisibility(countdown == null ? View.GONE : View.VISIBLE);
        if (countdown == null) return;
        if (!countdown.contentEquals(candleCountdown.getText())) {
            candleCountdown.setText(countdown);
            candleCountdown.setContentDescription(IslandLanguage.text(this, "收盘倒计时") + " " + countdown);
        }
        if (resumed) handler.postDelayed(clockTick, 1000 - now % 1000);
    }

    private String format(double price) { return new MarketData.Quote(price, null, 0).priceLabel(id); }
    private String pointDate(long time) {
        return (range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK ? longDates : dates)
                .format(new Date(time));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (requestedRange != null) out.putString("range", requestedRange.name());
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (job != null) job.cancel(true);
        statsWorker.shutdownNow();
        quoteWorker.shutdownNow();
        pageWorker.shutdownNow();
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
        // Only the display axis compresses closed sessions. Stored drawings use real timestamps.
        private TradingAxis sessions;

        private double axisAt(int index) {
            return sessions == null ? points.get(index).time : sessions.at(index);
        }

        private double axisFor(long timestamp) {
            return sessions == null ? timestamp : sessions.coordinate(timestamp);
        }

        private long timestamp(double axis) {
            return sessions == null ? Math.round(axis) : sessions.timestamp(axis);
        }

        private void updateDates() {
            if (sessions == null) {
                startDate.setText(pointDate((long) screenStart));
                endDate.setText(pointDate((long) (screenStart + screenSpan)));
            } else {
                startDate.setText(pointDate(sessions.nearest(screenStart)));
                endDate.setText(pointDate(sessions.nearest(screenStart + screenSpan)));
            }
        }
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DashPathEffect markDash = new DashPathEffect(new float[]{ui.dp(4), ui.dp(3)}, 0);
        private final Path graph = new Path();
        private final String[] axis = new String[4];
        private final DecimalFormat legendNumber = new DecimalFormat("0.00####");
        private final String volumeTitle = IslandLanguage.text(TrendActivity.this, "量能");
        private int up, down;
        private int[] colors, bandColors, macdColors;
        private final int touchSlop = ViewConfiguration.get(TrendActivity.this).getScaledTouchSlop();
        private List<MarketData.TrendPoint> points = Collections.emptyList();
        private double floor, ceiling;
        private long minGap;
        private int selected = -1;
        private float downX, downY;
        private boolean dragging, scrubbing, multiTouch, hadAnchor;
        private float cursorLevel = Float.NaN;
        private final Runnable beginInspection = () -> {
            if (drawing || dragging || multiTouch || !isShown() || points.size() < 2) return;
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
        private final android.graphics.RectF extremaBox = new android.graphics.RectF();
        private final android.graphics.RectF highBox = new android.graphics.RectF();
        private MarketData.TrendPoint visibleHigh, visibleLow;
        private String visibleHighLabel, visibleLowLabel;
        private final ScaleGestureDetector pinch;

        Plot() {
            super(TrendActivity.this);
            setFocusable(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            pinch = new ScaleGestureDetector(TrendActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private double previousFocus;

                private double focus(ScaleGestureDetector detector) {
                    return Math.max(0, Math.min(1, (detector.getFocusX() - left()) / (right() - left())));
                }

                @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                    previousFocus = focus(detector);
                    getParent().requestDisallowInterceptTouchEvent(true);
                    select(-1);
                    return !drawing;
                }

                @Override public boolean onScale(ScaleGestureDetector detector) {
                    double focus = focus(detector);
                    double maxSpan = axisAt(points.size() - 1) - axisAt(0) + minGap;
                    double next = Math.min(maxSpan, Math.max(Math.min(maxSpan, minGap * 8.0), screenSpan / detector.getScaleFactor()));
                    screenStart += screenSpan * previousFocus - next * focus;
                    screenSpan = next;
                    previousFocus = focus;
                    viewportChanged();
                    return true;
                }
            });
        }

        private void applyPalette() {
            up = DisplayOptions.changeColor(TrendActivity.this, 1d, ui.dark, ui.secondary);
            down = DisplayOptions.changeColor(TrendActivity.this, -1d, ui.dark, ui.secondary);
            colors = ui.dark ? new int[]{0xffffbf61, 0xff80b6ff, 0xffca90fa}
                    : new int[]{0xffab6207, 0xff3567c8, 0xff9352ba};
            macdColors = ui.dark ? new int[]{0xffffc755, 0xffbf9cff, ui.secondary}
                    : new int[]{0xffb95e00, 0xff7042cc, ui.secondary};
            bandColors = ui.dark ? new int[]{0xffffa36f, 0xff64c9e8, 0xfff897cf}
                    : new int[]{0xffc45c16, 0xff087d9d, 0xffb74088};
        }

        private int direction(double change) { return change > 0 ? up : change < 0 ? down : ui.secondary; }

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
                updateDates();
                updateScale();
                select(-1);
            }
        }

        private void viewportChanged() {
            double first = axisAt(0) - minGap / 2d;
            double last = points.get(points.size() - 1).time + minGap / 2d;
            screenStart = Math.max(first, Math.min(last - screenSpan * .25, screenStart));
            if (screenStart - first <= Math.max(24 * minGap, screenSpan * .4)) loadEarlier();
            updateDates();
            updateScale();
            select(-1);
        }

        void update(List<MarketData.TrendPoint> values, boolean preserveViewport) {
            boolean keepViewport = preserveViewport && !points.isEmpty() && !atLatest();
            double oldLast = points.isEmpty() ? 0 : points.get(points.size() - 1).time;
            double offset = screenStart + screenSpan - latestStart - latestSpan;
            boolean followWithOffset = keepViewport && oldLast <= screenStart + screenSpan;
            long visibleTime = keepViewport ? timestamp(screenStart) : 0;
            points = values;
            sessions = StockFeed.isStock(id) ? new TradingAxis(values, range.duration) : null;
            if (keepViewport && sessions != null) screenStart = axisFor(visibleTime);
            minGap = Long.MAX_VALUE;
            for (int i = 1; i < values.size(); i++) {
                minGap = Math.min(minGap, values.get(i).time - values.get(i - 1).time);
            }
            if (sessions != null) minGap = range.duration;
            latestStart = axisAt(Math.max(0, values.size() - 54)) - minGap / 2d;
            latestSpan = defaultSpan(getWidth());
            if (keepViewport) {
                if (followWithOffset && values.get(values.size() - 1).time != oldLast) {
                    screenStart = latestStart + latestSpan + offset - screenSpan;
                }
                screenStart = Math.max(axisAt(0) - minGap / 2d, screenStart);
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
            }
            double[] fast = ema(closes, 12), slow = ema(closes, 26), main = new double[values.size()];
            for (int i = 0; i < main.length; i++) main[i] = fast[i] - slow[i];
            double[] signal = ema(main, 9);
            double[] histogram = new double[main.length];
            for (int i = 0; i < main.length; i++) histogram[i] = main[i] - signal[i];
            macd = new double[][]{main, signal, histogram};
            updateScale();
            setContentDescription(new MarketData.Asset(id).symbol + " "
                    + IslandLanguage.text(TrendActivity.this, range.title)
                    + " " + localized.getString(R.string.trend_candles_chart));
        }

        // Reserve enough space for the quote tag, without shrinking or clipping the plot.
        private double defaultSpan(int width) {
            if (width == 0) width = getResources().getDisplayMetrics().widthPixels;
            double gap = Math.min(.33, Math.max(.17, (double) ui.dp(PRICE_BADGE_WIDTH + 18) / width));
            double extent = points.get(points.size() - 1).time - latestStart;
            return extent + Math.max(minGap / 2d, extent * gap / (1 - gap));
        }

        private void updateTD() {
            tdCounts = null;
            if ((studiesMask & TD_STUDY) == 0) return;
            double[] closes = new double[points.size()];
            for (int i = 0; i < closes.length; i++) closes[i] = points.get(i).close;
            tdCounts = TdSequence.counts(closes);
        }

        void updateScale() {
            if (points.isEmpty()) return;
            double visibleStart = screenStart - minGap / 2d;
            double visibleEnd = screenStart + screenSpan + minGap / 2d;
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            visibleHigh = null;
            visibleLow = null;
            for (int i = 0; i < points.size(); i++) {
                MarketData.TrendPoint point = points.get(i);
                double coordinate = axisAt(i);
                if (coordinate < visibleStart || coordinate > visibleEnd) continue;
                min = Math.min(min, point.low);
                max = Math.max(max, point.high);
                if (coordinate >= screenStart && coordinate <= screenStart + screenSpan) {
                    if (visibleHigh == null || point.high > visibleHigh.high) visibleHigh = point;
                    if (visibleLow == null || point.low < visibleLow.low) visibleLow = point;
                }
                if ((studiesMask & 1) != 0) {
                    for (double[] average : averages) {
                        if (!Double.isFinite(average[i])) continue;
                        min = Math.min(min, average[i]);
                        max = Math.max(max, average[i]);
                    }
                }
                if ((studiesMask & 2) != 0 && Double.isFinite(bands[0][i])) {
                    min = Math.min(min, bands[2][i]);
                    max = Math.max(max, bands[0][i]);
                }
            }
            visibleHighLabel = visibleHigh == null ? null : new MarketData.Quote(visibleHigh.high, null, 0).amountLabel();
            visibleLowLabel = visibleLow == null ? null : new MarketData.Quote(visibleLow.low, null, 0).amountLabel();
            MarketData.TrendPoint latest = points.get(points.size() - 1);
            if (!Double.isFinite(min)) {
                min = latest.low;
                max = latest.high;
            }
            if (stockHeadline != null && axisAt(points.size() - 1) >= screenStart && axisAt(points.size() - 1) <= screenStart + screenSpan) {
                min = Math.min(min, stockHeadline.price);
                max = Math.max(max, stockHeadline.price);
            }
            double pad = Math.max(max * .0001, (max - min) * .07);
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
            positionLatestBadge();
            positionTimeAxis();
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

        private int studiesHeight() {
            int volume = (studiesMask & 4) != 0 ? ui.dp(VOLUME_HEIGHT) : 0;
            if ((studiesMask & 32) != 0) volume += ui.dp(58);
            if ((studiesMask & 8) == 0) return volume;
            int macdHeight = Math.round(getHeight() * (volume == 0 ? .28f : .23f));
            return volume + Math.max(ui.dp(46), Math.min(ui.dp(132), macdHeight));
        }

        private int pricePaneBottom() {
            return getHeight() - studiesHeight() - ui.dp(TIME_AXIS_HEIGHT);
        }

        private int tdInset() {
            return (studiesMask & TD_STUDY) != 0 ? ui.dp(20) : 0;
        }

        private float priceTop() {
            return ui.dp(14 + 13 * Integer.bitCount(studiesMask & 3)) + tdInset();
        }

        private float priceBottom() { return pricePaneBottom() - tdInset(); }

        private float left() { return 0; }

        private float right() { return Math.max(1, getWidth()); }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            if (width != oldWidth && !points.isEmpty()) {
                boolean following = atLatest();
                latestSpan = defaultSpan(width);
                if (following) {
                    screenSpan = latestSpan;
                    updateDates();
                    updateScale();
                }
            }
            positionLatestBadge();
            positionTimeAxis();
        }

        private void positionTimeAxis() {
            timeAxis.setTranslationY(-studiesHeight());
            MarketData.TrendPoint point = selected >= 0 && selected < points.size() ? points.get(selected) : null;
            float x = point == null ? Float.NaN : xAt(point, left(), right());
            boolean visible = x >= left() && x <= right();
            cursorTime.setVisibility(visible ? View.VISIBLE : View.GONE);
            int width = cursorTime.getLayoutParams().width;
            float labelX = Math.max(0, Math.min(getWidth() - width, x - width / 2f));
            // Leave the other timestamps visible unless the inspection label covers them.
            startDate.setVisibility(visible && labelX < ui.dp(18) + startDate.getPaint().measureText(startDate.getText().toString())
                    ? View.INVISIBLE : View.VISIBLE);
            endDate.setVisibility(visible && labelX + width > getWidth() - ui.dp(18) - endDate.getPaint().measureText(endDate.getText().toString())
                    ? View.INVISIBLE : View.VISIBLE);
            if (visible) {
                cursorTime.setTranslationX(labelX);
                boolean sessionBar = StockFeed.isStock(id) && (range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK);
                cursorTime.setText(sessionBar ? pointDate(point.time) : dates.format(new Date(point.time + 1 - range.duration)));
            }
        }

        private void positionLatestBadge() {
            if (history == null || getWidth() == 0 || getHeight() == 0 || points.isEmpty() || !chartFrame.isShown()) return;
            MarketData.TrendPoint latest = points.get(points.size() - 1);
            float tip = xAt(latest, left(), right());
            float top = priceTop(), bottom = priceBottom();
            float y = Math.max(ui.dp(17), Math.min(pricePaneBottom() - ui.dp(17), yAt(referencePrice(latest), top, bottom)));
            boolean show = tip >= left() && tip <= right();
            if (selected >= 0) {
                float cursorY = Float.isNaN(cursorLevel) ? yAt(points.get(selected).close, top, bottom)
                        : top + cursorLevel * (bottom - top);
                if (Math.abs(cursorY - y) < ui.dp(25)) show = false;
            }
            latestBadge.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            if (show) {
                latestBadge.setTranslationY(y - ui.dp(17));
                String label = new MarketData.Quote(referencePrice(latest), null, 0).amountLabel();
                if (!label.contentEquals(latestPrice.getText())) {
                    latestPrice.setText(label);
                    latestPrice.setContentDescription(IslandLanguage.text(TrendActivity.this, "最新成交价") + " " + label);
                }
            }
            refreshCountdown();
        }

        private float timeX(long time, float left, float right) {
            return left + (right - left) * (float) ((axisFor(time) - screenStart) / screenSpan);
        }

        private float xAt(MarketData.TrendPoint point, float left, float right) {
            return timeX(point.time, left, right);
        }

        private Anchor anchor(float x, float y) {
            float top = priceTop(), bottom = priceBottom();
            double fraction = Math.max(0, Math.min(1, (x - left()) / (right() - left())));
            double level = Math.max(0, Math.min(1, (bottom - y) / (bottom - top)));
            return new Anchor(timestamp(screenStart + screenSpan * fraction), floor + level * (ceiling - floor));
        }
        private float yAt(double close, float top, float bottom) {
            return bottom - (bottom - top) * (float) ((close - floor) / (ceiling - floor));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (points.size() < 2) return;
            float left = left(), right = right(), top = priceTop(), bottom = priceBottom();
            paint.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density * .55f));
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(ui.dp(10));
            paint.setColor(ui.border);
            paint.setAlpha(165);
            for (int row = 0; row < axis.length; row++) {
                float y = top + (bottom - top) * row / (axis.length - 1);
                canvas.drawLine(left, y, right, y, paint);
            }
            for (int column = 1; column <= 3; column++) {
                float x = left + (right - left) * column / 4;
                canvas.drawLine(x, top, x, bottom, paint);
            }
            drawCandles(canvas, left, top, right, bottom);
            drawStudies(canvas, left, top, right, bottom);
            MarketData.TrendPoint latest = points.get(points.size() - 1);
            float tip = xAt(latest, left, right);
            if (tip >= left && tip <= right) {
                float level = yAt(referencePrice(latest), top, bottom);
                paint.setColor(liveColor);
                paint.setAlpha(190);
                paint.setStrokeWidth(ui.dp(1));
                paint.setPathEffect(markDash);
                float end = Math.max(tip, right - ui.dp(PRICE_BADGE_WIDTH + 5));
                canvas.drawLine(tip, level, end, level, paint);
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
            drawPriceLabels(canvas, right, top, bottom);
            drawVisibleExtrema(canvas, left, top, right, bottom);

            if (selected >= 0) {
                MarketData.TrendPoint point = points.get(selected);
                drawCrosshair(canvas, point, xAt(point, left, right), left, right, top, bottom);
            }
        }

        private void drawVisibleExtrema(Canvas canvas, float left, float top, float right, float bottom) {
            if (visibleHigh == null || visibleLow == null) return;
            float cursorX = Float.NaN, cursorY = Float.NaN;
            if (selected >= 0) {
                MarketData.TrendPoint candle = points.get(selected);
                cursorX = xAt(candle, left, right);
                if (cursorX >= left && cursorX <= right) {
                    cursorY = Float.isNaN(cursorLevel) ? yAt(candle.close, top, bottom) : top + cursorLevel * (bottom - top);
                }
            }
            float rightLimit = right - ui.dp(PRICE_BADGE_WIDTH + 10);
            highBox.setEmpty();
            if (drawExtremum(canvas, visibleHighLabel, xAt(visibleHigh, left, right),
                    yAt(visibleHigh.high, top, bottom), left, rightLimit, top, bottom, cursorX, cursorY, true)) {
                highBox.set(extremaBox);
            }
            if (visibleLow.low != visibleHigh.high) {
                drawExtremum(canvas, visibleLowLabel, xAt(visibleLow, left, right),
                        yAt(visibleLow.low, top, bottom), left, rightLimit, top, bottom, cursorX, cursorY, false);
            }
        }

        private boolean drawExtremum(Canvas canvas, String label, float wickX, float wickY,
                                       float left, float right, float top, float bottom,
                                       float cursorX, float cursorY, boolean high) {
            paint.setTextSize(ui.dp(10));
            float width = paint.measureText(label) + ui.dp(7);
            if (right - left < width) return false;
            float half = ui.dp(7);
            float center = Math.max(top + half, Math.min(bottom - half, wickY + (high ? -ui.dp(9) : ui.dp(9))));
            for (int step = 0; step < 3; step++) {
                float y = center + (step == 0 ? 0 : ((step == 1) == high ? -ui.dp(13) : ui.dp(13)));
                if (y - half < top || y + half > bottom || Math.abs(cursorY - y) < half + ui.dp(3)) continue;
                for (int side = 0; side < 2; side++) {
                    float x = side == 0 ? wickX + ui.dp(10) : wickX - ui.dp(10) - width;
                    x = Math.max(left, Math.min(right - width, x));
                    extremaBox.set(x, y - half, x + width, y + half);
                    if (android.graphics.RectF.intersects(extremaBox, highBox)
                            || cursorX >= x - ui.dp(3) && cursorX <= x + width + ui.dp(3)) continue;
                    paint.setColor(ui.secondary);
                    paint.setStrokeWidth(ui.dp(1));
                    canvas.drawLine(wickX, wickY, Math.max(x, Math.min(x + width, wickX)), y, paint);
                    paint.setColor(chartBackground());
                    canvas.drawRoundRect(extremaBox, ui.dp(2), ui.dp(2), paint);
                    paint.setColor(ui.ink);
                    canvas.drawText(label, x + ui.dp(3), y - (paint.ascent() + paint.descent()) / 2, paint);
                    return true;
                }
            }
            return false;
        }

        private void drawPriceLabels(Canvas canvas, float right, float top, float bottom) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ui.secondary);
            paint.setTextSize(ui.dp(10));
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setShadowLayer(ui.dp(2), 0, 0, chartBackground());
            for (int row = 0; row < axis.length; row++) {
                float y = top + (bottom - top) * row / (axis.length - 1);
                if (latestBadge.getVisibility() == View.VISIBLE
                        && Math.abs(y - latestBadge.getTranslationY() - ui.dp(17)) < ui.dp(24)) continue;
                canvas.drawText(axis[row], right - ui.dp(7), y + ui.dp(3), paint);
            }
            paint.clearShadowLayer();
            paint.setTextAlign(Paint.Align.LEFT);
        }

        private void drawCrosshair(Canvas canvas, MarketData.TrendPoint candle, float x,
                                   float left, float right, float top, float bottom) {
            if (x < left || x > right) return;
            float y = Float.isNaN(cursorLevel) ? yAt(candle.close, top, bottom) : top + cursorLevel * (bottom - top);
            double value = floor + (bottom - y) / (bottom - top) * (ceiling - floor);
            paint.setColor(ui.secondary);
            paint.setStrokeWidth(ui.dp(1));
            paint.setPathEffect(markDash);
            canvas.drawLine(x, top, x, pricePaneBottom(), paint);
            if (studiesHeight() > 0) {
                canvas.drawLine(x, getHeight() - studiesHeight(), x, getHeight(), paint);
            }
            canvas.drawLine(left, y, right, y, paint);
            paint.setPathEffect(null);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(chartBackground());
            canvas.drawCircle(x, y, ui.dp(4), paint);
            paint.setColor(ui.ink);
            canvas.drawCircle(x, y, ui.dp(2), paint);
            paint.setTextSize(ui.dp(10));
            String label = new MarketData.Quote(value, null, 0).amountLabel();
            float edge = right - ui.dp(5);
            float labelY = Math.max(ui.dp(9), Math.min(pricePaneBottom() - ui.dp(9), y));
            float width = paint.measureText(label);
            canvas.drawRoundRect(edge - width - ui.dp(8), labelY - ui.dp(8), edge, labelY + ui.dp(8),
                    ui.dp(4), ui.dp(4), paint);
            paint.setColor(chartBackground());
            canvas.drawText(label, edge - width - ui.dp(4), labelY - (paint.ascent() + paint.descent()) / 2, paint);
        }

        private void drawCandles(Canvas canvas, float left, float top, float right, float bottom) {
            float half = candleHalfWidth(left, right);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeWidth(ui.dp(1));
            paint.setStrokeCap(Paint.Cap.BUTT);
            canvas.save();
            canvas.clipRect(left, top, right, bottom);
            for (MarketData.TrendPoint point : points) {
                float x = xAt(point, left, right);
                float open = yAt(point.open, top, bottom), close = yAt(point.close, top, bottom);
                paint.setColor(direction(point.close - point.open));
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
                int color = above ? up : down;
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
                paint.setColor(milestone ? color : chartBackground());
                canvas.drawPath(tdBadge, paint);
                if (!milestone) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(color);
                    canvas.drawPath(tdBadge, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                paint.setColor(milestone ? chartBackground() : color);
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
            return new Segment(new Anchor(timestamp(axisFor(original.start.time) + timeShift), original.start.price + priceShift),
                    new Anchor(timestamp(axisFor(original.end.time) + timeShift), original.end.price + priceShift));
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
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(color);
            paint.setAlpha(218);
            canvas.drawPath(graph, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawStudies(Canvas canvas, float left, float top, float right, float bottom) {
            canvas.save();
            canvas.clipRect(left, top, right, bottom);
            for (int i = 0; i < colors.length; i++) {
                if ((studiesMask & 1) != 0) drawSeries(canvas, averages[i], colors[i], left, top, right, bottom, floor, ceiling);
                if ((studiesMask & 2) != 0) drawSeries(canvas, bands[i], bandColors[i], left, top, right, bottom, floor, ceiling);
            }
            canvas.restore();
            int index = selected >= 0 ? selected : nearestIndex(right);
            float legendY = ui.dp(12);
            if ((studiesMask & 1) != 0) {
                drawLegend(canvas, new String[]{"MA 5", "MA 10", "MA 20"}, averages, colors, index, legendY);
                legendY += ui.dp(13);
            }
            if ((studiesMask & 2) != 0) {
                drawLegend(canvas, new String[]{"BOLL UP", "BOLL MB", "BOLL DN"}, bands, bandColors, index, legendY);
            }
            float next = getHeight() - studiesHeight();
            if ((studiesMask & 4) != 0) {
                double maximum = 0;
                for (int i = 0; i < points.size(); i++) {
                    if (axisAt(i) < screenStart || axisAt(i) > screenStart + screenSpan) continue;
                    MarketData.TrendPoint point = points.get(i);
                    if (Double.isFinite(point.volume)) maximum = Math.max(maximum, point.volume);
                }
                double volume = points.get(index).volume;
                drawPaneLabel(canvas, Double.isFinite(volume) ? volumeTitle + "  " + legendNumber.format(volume)
                        : volumeTitle, left, right, next);
                canvas.save();
                canvas.clipRect(left, next + ui.dp(14), right, next + ui.dp(45));
                if (maximum > 0) {
                    float half = candleHalfWidth(left, right);
                    for (MarketData.TrendPoint point : points) {
                        if (!Double.isFinite(point.volume) || point.volume <= 0) continue;
                        float x = xAt(point, left, right), base = next + ui.dp(45);
                        paint.setColor(direction(point.close - point.open));
                        paint.setAlpha(175);
                        canvas.drawRect(x - half, base - ui.dp(30) * (float) (point.volume / maximum), x + half, base, paint);
                    }
                }
                canvas.restore();
                next += ui.dp(VOLUME_HEIGHT);
            }
            if ((studiesMask & 32) != 0) {
                drawInterest(canvas, left, right, next, index);
                next += ui.dp(58);
            }
            if ((studiesMask & 8) != 0) drawMacd(canvas, left, right, next, index);
        }

        private void drawInterest(Canvas canvas, float left, float right, float top, int index) {
            Double current = openInterest.get(points.get(index).time);
            drawPaneLabel(canvas, "OI  " + (current == null ? "—" : legendNumber.format(current)), left, right, top);
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (MarketData.TrendPoint point : points) {
                Double value = openInterest.get(point.time);
                if (value == null) continue;
                float x = xAt(point, left, right);
                if (x < left || x > right) continue;
                low = Math.min(low, value);
                high = Math.max(high, value);
            }
            if (!Double.isFinite(low)) return;
            Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
            pen.setColor(ui.dark ? 0xff87afff : 0xff376ddb);
            pen.setStrokeWidth(ui.dp(1) * 1.5f);
            float px = 0, py = 0;
            boolean linked = false;
            for (MarketData.TrendPoint point : points) {
                Double value = openInterest.get(point.time);
                float x = xAt(point, left, right);
                if (value == null || x < left || x > right) { linked = false; continue; }
                float y = top + ui.dp(52) - ui.dp(32) * (high == low ? .5f : (float)((value-low)/(high-low)));
                if (linked) canvas.drawLine(px, py, x, y, pen);
                else canvas.drawCircle(x, y, ui.dp(2), pen);
                px = x; py = y; linked = true;
            }
        }

        private void drawMacd(Canvas canvas, float left, float right, float top, int index) {
            double[] histogram = macd[2];
            macdColors[2] = direction(histogram[index]);
            drawPaneLabel(canvas, "", left, right, top);
            drawLegend(canvas, new String[]{"DIF", "DEA", "MACD"}, macd, macdColors, index, top + ui.dp(12));

            // Fit all three series and zero to the visible time window on one scale.
            double low = 0, high = 0;
            double start = screenStart - minGap * .5, end = screenStart + screenSpan + minGap * .5;
            for (int i = 0; i < points.size(); i++) {
                double time = axisAt(i);
                if (time < start || time > end) continue;
                for (double[] series : macd) {
                    if (!Double.isFinite(series[i])) continue;
                    low = Math.min(low, series[i]);
                    high = Math.max(high, series[i]);
                }
            }
            double margin = high > low ? (high - low) * .08 : 1;
            low -= margin;
            high += margin;
            float chartTop = top + ui.dp(17), bottom = getHeight() - ui.dp(4);
            float base = bottom - (bottom - chartTop) * (float) (-low / (high - low));
            float density = getResources().getDisplayMetrics().density;
            float width = Math.max(1f, Math.min(ui.dp(20), (right - left) * .80f * minGap / (float) screenSpan));
            canvas.save();
            canvas.clipRect(left, chartTop, right, bottom);
            paint.setColor(ui.secondary);
            paint.setAlpha(150);
            paint.setStrokeWidth(Math.max(1f, .65f * density));
            canvas.drawLine(left, base, right, base, paint);
            for (int i = 0; i < points.size(); i++) {
                MarketData.TrendPoint point = points.get(i);
                double value = histogram[i];
                if (axisAt(i) < start || axisAt(i) > end || !Double.isFinite(value) || value == 0) continue;
                float x = xAt(point, left, right);
                float height = Math.max(.65f * density, (bottom - chartTop) * (float) (Math.abs(value) / (high - low)));
                float y = value > 0 ? base - height : base;
                // Use the actual preceding candle even at the left edge of a zoomed chart.
                boolean hollow = i > 0 && Math.signum(value) == Math.signum(histogram[i - 1])
                        && Math.abs(value) < Math.abs(histogram[i - 1]);
                float border = Math.min(1.2f * density, Math.min(width * .22f, height * .25f));
                paint.setColor(direction(value));
                if (hollow && border >= .45f * density) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(border);
                    float inset = border / 2;
                    canvas.drawRect(x - width / 2 + inset, y + inset, x + width / 2 - inset, y + height - inset, paint);
                    paint.setStyle(Paint.Style.FILL);
                } else {
                    if (hollow) paint.setAlpha(132);
                    canvas.drawRect(x - width / 2, y, x + width / 2, y + height, paint);
                }
            }
            for (int i = 0; i < 2; i++) {
                drawSeries(canvas, macd[i], macdColors[i], left, chartTop, right, bottom, low, high);
            }
            canvas.restore();
        }

        private void drawLegend(Canvas canvas, String[] titles, double[][] series, int[] colors, int index, float y) {
            float size = ui.dp(10), spacing = ui.dp(9), margin = ui.dp(14);
            paint.setTextSize(size);
            String[] labels = new String[titles.length];
            float width = spacing * (titles.length - 1);
            for (int i = 0; i < labels.length; i++) {
                double value = series[i][index];
                labels[i] = titles[i] + " " + (Double.isFinite(value)
                        ? legendNumber.format(value) : "—");
                width += paint.measureText(labels[i]);
            }
            if (width > getWidth() - 2 * margin) paint.setTextSize(size * (getWidth() - 2 * margin) / width);
            float x = margin;
            for (int i = 0; i < labels.length; i++) {
                paint.setColor(colors[i]);
                canvas.drawText(labels[i], x, y, paint);
                x += paint.measureText(labels[i]) + spacing;
            }
            paint.setTextSize(size);
        }

        private void drawPaneLabel(Canvas canvas, String label, float left, float right, float top) {
            paint.setColor(ui.border);
            canvas.drawLine(left, top, right, top, paint);
            paint.setColor(ui.secondary);
            canvas.drawText(label, left + ui.dp(14), top + ui.dp(12), paint);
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
                float half = candleHalfWidth(left, right);
                boolean hit = Math.abs(px - x) <= Math.min(half * 1.45f, Math.max(ui.dp(8), half))
                        && y >= yAt(point.high, top, bottom) - ui.dp(9)
                        && y <= yAt(point.low, top, bottom) + ui.dp(9);
                if (hit) {
                    select(nearest == points.size() - 1 ? -1 : nearest);
                    return;
                }
            }
            if (selected >= 0 || !atLatest()) resetViewport();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (history == null || points.size() < 2) return false;
            if (drawing) return drawTouch(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                removeCallbacks(beginInspection);
                multiTouch = true;
                scrubbing = false;
                clearLineSelection();
                select(-1);
            }
            pinch.onTouchEvent(event);
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    lastX = downX;
                    dragging = scrubbing = multiTouch = false;
                    pressedLine = hitLine(downX, downY);
                    if (downX >= left() && downX <= right()
                            && downY >= priceTop() && downY <= priceBottom()) {
                        postDelayed(beginInspection, ViewConfiguration.getLongPressTimeout());
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (pinch.isInProgress()) {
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
                        screenStart -= (event.getX() - lastX) / (right() - left()) * screenSpan;
                        viewportChanged();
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
            if (history != null && !points.isEmpty() && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                int current = selected < 0 ? points.size() - 1 : selected;
                int next = current + (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                select(Math.max(0, Math.min(points.size() - 1, next)));
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
    }
}
