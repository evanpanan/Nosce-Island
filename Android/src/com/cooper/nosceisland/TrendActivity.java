package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class TrendActivity extends Activity {
    private static final String ASSET = "asset";
    private static final String CANDLES = "trend_candles";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private SimpleDateFormat dates;
    private SimpleDateFormat longDates;
    private final TextView[] rangeControls = new TextView[MarketData.TrendRange.values().length];
    private MarketData.TrendRange range = MarketData.TrendRange.QUARTER_HOUR;
    private Future<?> job;
    private int generation;
    private String id;
    private IslandUi ui;
    private TextView title, source, summary, amount, extrema, startDate, endDate, retry, reset;
    private LinearLayout column, datesRow, assetHeading, candleReadout;
    private TextView lineMode, candleMode;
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
        dates = new SimpleDateFormat("MM-dd HH:mm", IslandLanguage.locale(this));
        longDates = new SimpleDateFormat("yyyy-MM-dd", IslandLanguage.locale(this));
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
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
        load(range);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String next = intent.getStringExtra(ASSET);
        if (next == null || next.isEmpty() || next.equals(id)) return;
        setIntent(intent);
        id = next;
        showAsset();
        load(range);
    }

    @Override protected void onResume() {
        super.onResume();
        if (column != null) FloatingCardService.restoreFromActivity(this);
    }

    private ScrollView content() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(ui.paper);
        scroll.setVerticalScrollBarEnabled(false);
        column = ui.column();
        scroll.addView(column);
        column.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(20));
        if (Build.VERSION.SDK_INT >= 30) {
            column.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(ui.dp(16) + bars.left, ui.dp(12) + bars.top,
                        ui.dp(16) + bars.right, ui.dp(20) + bars.bottom);
                return insets;
            });
        }

        TextView back = ui.button(IslandLanguage.text(this, "‹  返回"), 14, this::finish);
        back.setContentDescription(IslandLanguage.text(this, "返回"));
        column.addView(back, new LinearLayout.LayoutParams(-2, -2));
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
        ui.add(column, controls, 13);

        LinearLayout modes = ui.row();
        modes.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        modes.setBackground(ui.background(ui.surface, 17, ui.border));
        lineMode = ui.button(localized.getString(R.string.trend_line), 13, () -> selectMode(false));
        candleMode = ui.button(localized.getString(R.string.trend_candles), 13, () -> selectMode(true));
        modes.addView(lineMode, new LinearLayout.LayoutParams(0, -2, 1));
        modes.addView(candleMode, new LinearLayout.LayoutParams(0, -2, 1));
        ui.add(column, modes, 8);

        LinearLayout card = ui.column();
        card.setPadding(ui.dp(13), ui.dp(13), ui.dp(13), ui.dp(13));
        card.setBackground(ui.background(ui.surface, 22, ui.border));
        LinearLayout readout = ui.row();
        LinearLayout figures = ui.column();
        summary = ui.text("", 12, ui.secondary, false);
        figures.addView(summary);
        amount = ui.text("", 29, ui.ink, true);
        figures.addView(amount);
        readout.addView(figures, new LinearLayout.LayoutParams(0, -2, 1));
        reset = ui.button(IslandLanguage.text(this, "回到最新"), 12, () -> plot.select(-1));
        reset.setVisibility(View.GONE);
        readout.addView(reset);
        card.addView(readout);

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
        ui.add(card, candleReadout, 8);
        progress = new ProgressBar(this);
        LinearLayout.LayoutParams loading = new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26));
        loading.gravity = Gravity.CENTER_HORIZONTAL;
        loading.topMargin = loading.bottomMargin = ui.dp(24);
        card.addView(progress, loading);
        retry = ui.button(IslandLanguage.text(this, "重试"), 14, () -> load(range));
        retry.setVisibility(View.GONE);
        ui.add(card, retry, 12);

        plot = new Plot();
        card.addView(plot, new LinearLayout.LayoutParams(-1, ui.dp(260)));
        datesRow = ui.row();
        startDate = ui.text("", 11, ui.secondary, false);
        endDate = ui.text("", 11, ui.secondary, false);
        endDate.setGravity(Gravity.END);
        datesRow.addView(startDate, new LinearLayout.LayoutParams(0, -2, 1));
        datesRow.addView(endDate, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(datesRow);
        ui.add(column, card, 12);
        extrema = ui.text("", 12, ui.secondary, false);
        extrema.setGravity(Gravity.CENTER);
        ui.add(column, extrema, 12);
        return scroll;
    }

    private void showAsset() {
        MarketData.Asset asset = new MarketData.Asset(id);
        if (badge != null) assetHeading.removeView(badge);
        badge = ui.coin(asset.symbol, 39);
        assetHeading.addView(badge, 0);
        title.setText(asset.symbol + IslandLanguage.text(this, " 走势"));
        showSource();
    }

    private void showSource() {
        MarketData.Asset asset = new MarketData.Asset(id);
        String market = !MarketData.isBinance(id) && !asset.venue.isEmpty() ? id : MarketData.source(id);
        source.setText(market + (candles ? " · " + localized.getString(R.string.trend_completed_candles)
                : IslandLanguage.text(this, " · 成交 K 线收盘价")));
    }

    private void selectMode(boolean useCandles) {
        if (candles == useCandles) return;
        long time = plot.selected >= 0 && history != null ? plot.points.get(plot.selected).time : -1;
        candles = useCandles;
        DisplayOptions.settings(this).edit().putBoolean(CANDLES, candles).apply();
        showMode();
        showSource();
        if (history != null) showHistory(time);
    }

    private void showMode() {
        styleSelector(lineMode, !candles);
        styleSelector(candleMode, candles);
    }

    private void styleSelector(TextView control, boolean selected) {
        control.setSelected(selected);
        control.setTextColor(selected ? ui.accent : ui.secondary);
        control.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 12, Color.TRANSPARENT));
    }

    private void load(MarketData.TrendRange next) {
        range = next;
        history = null;
        int request = ++generation;
        if (job != null) job.cancel(true);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = rangeControls[option.ordinal()];
            boolean selected = option == range;
            styleSelector(control, selected);
        }
        summary.setText(IslandLanguage.text(this, "正在加载走势…"));
        amount.setText("");
        reset.setVisibility(View.GONE);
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
        showHistory(-1);
    }

    private void showHistory(long selectedTime) {
        List<MarketData.TrendPoint> points = history;
        if (candles) {
            points = new ArrayList<>();
            for (MarketData.TrendPoint point : history) if (point.hasCandle()) points.add(point);
        }
        if (points.size() < 2) {
            amount.setText("");
            reset.setVisibility(View.GONE);
            setChartVisible(false);
            showError(candles ? localized.getString(R.string.trend_candles_insufficient)
                    : IslandLanguage.text(this, "所选时间段内的历史收盘数据不足"));
            return;
        }
        progress.setVisibility(View.GONE);
        retry.setVisibility(View.GONE);
        plot.update(points);
        int index = -1;
        for (int i = 0; i < points.size(); i++) {
            if (points.get(i).time == selectedTime) {
                index = i;
                break;
            }
        }
        plot.select(index);
        extrema.setText(IslandLanguage.text(this, "最低 ") + format(plot.low) + IslandLanguage.text(this, "     最高 ") + format(plot.high));
        startDate.setText(pointDate(points.get(0).time));
        endDate.setText(pointDate(points.get(points.size() - 1).time));
        setChartVisible(true);
    }

    private void readPoint(MarketData.TrendPoint point, boolean selected) {
        summary.setText((selected ? IslandLanguage.text(this, "历史收盘") : IslandLanguage.text(this, "最近收盘")) + " · " + pointDate(point.time));
        amount.setText(format(point.close));
        reset.setVisibility(selected ? View.VISIBLE : View.GONE);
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
        candleReadout.setVisibility(visible && candles ? View.VISIBLE : View.GONE);
        extrema.setVisibility(state);
        datesRow.setVisibility(state);
    }

    private String format(double price) { return new MarketData.Quote(price, null, 0).priceLabel(id); }
    private String pointDate(long time) {
        return (range == MarketData.TrendRange.DAY || range == MarketData.TrendRange.WEEK ? longDates : dates)
                .format(new Date(time));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("range", range.name());
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (job != null) job.cancel(true);
        worker.shutdownNow();
        super.onDestroy();
    }

    private final class Plot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path graph = new Path();
        private final Path area = new Path();
        private final String[] axis = new String[4];
        private final int touchSlop = ViewConfiguration.get(TrendActivity.this).getScaledTouchSlop();
        private List<MarketData.TrendPoint> points = Collections.emptyList();
        private double low, high, floor, ceiling;
        private long minGap;
        private int selected = -1;
        private float downX, downY;
        private boolean inspecting;

        Plot() {
            super(TrendActivity.this);
            setFocusable(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void update(List<MarketData.TrendPoint> values) {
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
            double pad = high == low ? high * .005 : (high - low) * .07;
            floor = Math.max(0, low - pad);
            ceiling = high + pad;
            DecimalFormat labels = new DecimalFormat(high >= 1000 ? "#,##0" : high >= 1 ? "0.00" : "0.0000##");
            for (int row = 0; row < axis.length; row++) {
                axis[row] = labels.format(ceiling - (ceiling - floor) * row / (axis.length - 1));
            }
            setContentDescription(new MarketData.Asset(id).symbol + " "
                    + IslandLanguage.text(TrendActivity.this, range.title)
                    + (candles ? " " + localized.getString(R.string.trend_candles_chart)
                    : IslandLanguage.text(TrendActivity.this, "历史收盘价折线图")));
        }

        void select(int index) {
            if (points.isEmpty()) return;
            selected = index;
            readPoint(points.get(index < 0 ? points.size() - 1 : index), index >= 0);
            invalidate();
        }

        private float left() { return ui.dp(5); }

        private float right() {
            paint.setTextSize(ui.dp(10));
            float label = 0;
            for (String tick : axis) label = Math.max(label, paint.measureText(tick));
            return Math.max(left() + 1, getWidth() - label - ui.dp(10));
        }

        private float xAt(MarketData.TrendPoint point, float left, float right) {
            if (candles) {
                float inset = Math.min(ui.dp(7), (right - left) / points.size() / 2f);
                left += inset;
                right -= inset;
            }
            long start = points.get(0).time;
            long span = points.get(points.size() - 1).time - start;
            return left + (right - left) * (float) ((point.time - start) / (double) span);
        }

        private float yAt(double close, float top, float bottom) {
            return bottom - (bottom - top) * (float) ((close - floor) / (ceiling - floor));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (points.size() < 2) return;
            float left = left(), right = right(), top = ui.dp(14), bottom = getHeight() - ui.dp(14);
            paint.setStrokeWidth(ui.dp(1));
            paint.setStyle(Paint.Style.FILL);
            for (int row = 0; row < axis.length; row++) {
                float y = top + (bottom - top) * row / (axis.length - 1);
                paint.setColor(ui.border);
                canvas.drawLine(left, y, right, y, paint);
                paint.setColor(ui.secondary);
                canvas.drawText(axis[row], right + ui.dp(6), y + ui.dp(3), paint);
            }
            if (candles) drawCandles(canvas, left, top, right, bottom);
            else drawLine(canvas, left, top, right, bottom);

            if (selected < 0) return;
            MarketData.TrendPoint point = points.get(selected);
            float x = xAt(point, left, right), y = yAt(point.close, top, bottom);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(ui.secondary);
            if (candles) paint.setAlpha(110);
            canvas.drawLine(x, top, x, bottom, paint);
            if (candles) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ui.surface);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setColor(ui.accent);
            canvas.drawCircle(x, y, ui.dp(3), paint);
        }

        private void drawLine(Canvas canvas, float left, float top, float right, float bottom) {
            graph.reset();
            for (int index = 0; index < points.size(); index++) {
                MarketData.TrendPoint point = points.get(index);
                float x = xAt(point, left, right), y = yAt(point.close, top, bottom);
                if (index == 0) graph.moveTo(x, y);
                else graph.lineTo(x, y);
            }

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
        }

        private void drawCandles(Canvas canvas, float left, float top, float right, float bottom) {
            long span = points.get(points.size() - 1).time - points.get(0).time;
            float half = Math.max(.65f, Math.min(ui.dp(7), (right - left) * .31f * minGap / span));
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

        private void inspect(float x) {
            int nearest = 0;
            float distance = Float.MAX_VALUE;
            float left = left(), right = right();
            for (int index = 0; index < points.size(); index++) {
                float delta = Math.abs(xAt(points.get(index), left, right) - x);
                if (delta < distance) { distance = delta; nearest = index; }
            }
            if (nearest != selected) select(nearest);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (points.size() < 2) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    inspecting = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = Math.abs(event.getX() - downX);
                    if (!inspecting && dx > touchSlop && dx > Math.abs(event.getY() - downY)) {
                        inspecting = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (inspecting) inspect(event.getX());
                    return true;
                case MotionEvent.ACTION_UP:
                    inspect(event.getX());
                    getParent().requestDisallowInterceptTouchEvent(false);
                    performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                default: return super.onTouchEvent(event);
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
