package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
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
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class TrendActivity extends Activity {
    private static final String ASSET = "asset";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat dates = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
    private final SimpleDateFormat longDates = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
    private final TextView[] rangeControls = new TextView[MarketData.TrendRange.values().length];
    private MarketData.TrendRange range = MarketData.TrendRange.QUARTER_HOUR;
    private Future<?> job;
    private int generation;
    private String id;
    private IslandUi ui;
    private TextView title, source, summary, amount, extrema, startDate, endDate, retry, reset;
    private LinearLayout column, datesRow, assetHeading;
    private ProgressBar progress;
    private View badge;
    private Plot plot;
    private int systemTop;
    private int systemRight;

    static Intent intent(Context context, String id) {
        return new Intent(context, TrendActivity.class).putExtra(ASSET, id);
    }

    @Override protected void onCreate(Bundle state) {
        ui = new IslandUi(this);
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
        if (column == null) return;
        FloatingCardService.appVisible(true, this::applyOverlaySpace);
        FloatingCardService.restoreFromActivity(this);
        applyOverlaySpace();
    }

    @Override protected void onPause() {
        FloatingCardService.appVisible(false, null);
        super.onPause();
    }

    private void applyOverlaySpace() {
        int top = ui.dp(FloatingCardService.appTopClearance());
        int side = ui.dp(FloatingCardService.appSideClearance());
        column.setPadding(column.getPaddingLeft(), ui.dp(12) + systemTop + top,
                ui.dp(16) + systemRight + side, column.getPaddingBottom());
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
                systemTop = bars.top;
                systemRight = bars.right;
                view.setPadding(ui.dp(16) + bars.left, 0, ui.dp(16) + bars.right, ui.dp(20) + bars.bottom);
                applyOverlaySpace();
                return insets;
            });
        }

        TextView back = ui.button("‹  返回", 14, this::finish);
        back.setContentDescription("返回");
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
            TextView control = ui.button(option.title, 12, () -> {
                if (option != range || retry.getVisibility() == View.VISIBLE) load(option);
            });
            control.setPadding(ui.dp(2), 0, ui.dp(2), 0);
            control.setMinWidth(0);
            rangeControls[option.ordinal()] = control;
            controls.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
        }
        ui.add(column, controls, 13);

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
        reset = ui.button("回到最新", 12, () -> plot.select(-1));
        reset.setVisibility(View.GONE);
        readout.addView(reset);
        card.addView(readout);
        progress = new ProgressBar(this);
        LinearLayout.LayoutParams loading = new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26));
        loading.gravity = Gravity.CENTER_HORIZONTAL;
        loading.topMargin = loading.bottomMargin = ui.dp(24);
        card.addView(progress, loading);
        retry = ui.button("重试", 14, () -> load(range));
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
        title.setText(asset.symbol + " 走势");
        String market = !MarketData.isBinance(id) && !asset.venue.isEmpty() ? id : MarketData.source(id);
        source.setText(market + " · 成交 K 线收盘价");
    }

    private void load(MarketData.TrendRange next) {
        range = next;
        int request = ++generation;
        if (job != null) job.cancel(true);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            TextView control = rangeControls[option.ordinal()];
            boolean selected = option == range;
            control.setSelected(selected);
            control.setTextColor(selected ? ui.accent : ui.secondary);
            control.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 12, Color.TRANSPARENT));
        }
        summary.setText("正在加载走势…");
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
                runOnUiThread(() -> { if (current(request)) showError("暂时无法加载走势"); });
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
        if (points.size() < 2) {
            showError("所选时间段内的历史收盘数据不足");
            return;
        }
        progress.setVisibility(View.GONE);
        plot.update(points);
        plot.select(-1);
        extrema.setText("最低 " + format(plot.low) + "     最高 " + format(plot.high));
        startDate.setText(pointDate(points.get(0).time));
        endDate.setText(pointDate(points.get(points.size() - 1).time));
        setChartVisible(true);
    }

    private void readPoint(MarketData.TrendPoint point, boolean selected) {
        summary.setText((selected ? "历史收盘" : "最近收盘") + " · " + pointDate(point.time));
        amount.setText(format(point.close));
        reset.setVisibility(selected ? View.VISIBLE : View.GONE);
    }

    private void setChartVisible(boolean visible) {
        int state = visible ? View.VISIBLE : View.GONE;
        plot.setVisibility(state);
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
            low = high = values.get(0).close;
            for (MarketData.TrendPoint point : values) {
                low = Math.min(low, point.close);
                high = Math.max(high, point.close);
            }
            double pad = high == low ? high * .005 : (high - low) * .07;
            floor = Math.max(0, low - pad);
            ceiling = high + pad;
            DecimalFormat labels = new DecimalFormat(high >= 1000 ? "#,##0" : high >= 1 ? "0.00" : "0.0000##");
            for (int row = 0; row < axis.length; row++) {
                axis[row] = labels.format(ceiling - (ceiling - floor) * row / (axis.length - 1));
            }
            setContentDescription(new MarketData.Asset(id).symbol + " " + range.title + "历史收盘价折线图");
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

            if (selected < 0) return;
            MarketData.TrendPoint point = points.get(selected);
            float x = xAt(point, left, right), y = yAt(point.close, top, bottom);
            paint.setStrokeWidth(ui.dp(1));
            paint.setColor(ui.secondary);
            canvas.drawLine(x, top, x, bottom, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ui.surface);
            canvas.drawCircle(x, y, ui.dp(5), paint);
            paint.setColor(ui.accent);
            canvas.drawCircle(x, y, ui.dp(3), paint);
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
