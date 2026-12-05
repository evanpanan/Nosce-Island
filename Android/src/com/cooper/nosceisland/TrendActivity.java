package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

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

    static Intent intent(Context context, String id) {
        return new Intent(context, TrendActivity.class).putExtra(ASSET, id);
    }
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat dates = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
    private Future<?> job;
    private int generation;
    private String id;
    private MarketData.TrendRange range = MarketData.TrendRange.QUARTER_HOUR;
    private boolean dark;
    private int ink, muted, line, green;
    private TextView title, source, summary, axisDates, extrema;
    private LinearLayout column;
    private int systemTop;
    private final Button[] rangeControls = new Button[MarketData.TrendRange.values().length];
    private Button retry;
    private Plot plot;

    @Override protected void onCreate(Bundle state) {
        dark = DisplayOptions.dark(this);
        setTheme(dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        id = getIntent().getStringExtra(ASSET);
        if (id == null || id.isEmpty()) {
            finish();
            return;
        }
        if (state != null) range = MarketData.TrendRange.valueOf(state.getString("range",
                state.getBoolean("week") ? "FOUR_HOURS" : range.name()));
        ink = dark ? 0xffedf7f0 : 0xff18352d;
        muted = dark ? 0xffbdcfc3 : 0xff586e64;
        line = dark ? 0xff365445 : 0xffd8e3d8;
        green = dark ? 0xffade2c8 : 0xff28765b;
        setContentView(content());
        load(range);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String next = intent.getStringExtra(ASSET);
        if (next == null || next.isEmpty() || next.equals(id)) return;
        setIntent(intent);
        id = next;
        title.setText(id + " 走势");
        source.setText(MarketData.source(id) + " · 成交 K 线收盘价");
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

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && column != null) applyOverlaySpace();
    }

    private void applyOverlaySpace() {
        int reserved = FloatingCardService.isRunning()
                ? dp(FloatingCardService.appClearance(DisplayOptions.overlayStyle(this))) : 0;
        column.setPadding(column.getPaddingLeft(), dp(12) + systemTop + reserved,
                column.getPaddingRight(), column.getPaddingBottom());
    }

    private ScrollView content() {
        ScrollView scroll = new ScrollView(this);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(column);
        column.setPadding(dp(20), dp(12), dp(20), dp(20));
        if (Build.VERSION.SDK_INT >= 30) {
            column.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                systemTop = bars.top;
                view.setPadding(dp(20) + bars.left, 0, dp(20) + bars.right, dp(20) + bars.bottom);
                applyOverlaySpace();
                return insets;
            });
        }

        Button back = button("返回", this::finish);
        column.addView(back);
        title = label(id + " 走势", 25, ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        column.addView(title);
        source = label(MarketData.source(id) + " · 成交 K 线收盘价", 13, muted);
        column.addView(source);

        LinearLayout controls = new LinearLayout(this);
        controls.setPadding(0, dp(10), 0, dp(6));
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            Button control = button(option.title, () -> load(option));
            control.setPadding(dp(2), 0, dp(2), 0);
            control.setMinWidth(0);
            control.setMinimumWidth(0);
            control.setTextSize(12);
            rangeControls[option.ordinal()] = control;
            controls.addView(control, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        column.addView(controls);

        summary = label("", 15, ink);
        summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        column.addView(summary);
        retry = button("重试", () -> load(range));
        retry.setVisibility(View.GONE);
        column.addView(retry);

        extrema = label("", 12, muted);
        column.addView(extrema);
        plot = new Plot();
        column.addView(plot, new LinearLayout.LayoutParams(-1, dp(172)));
        axisDates = label("", 12, muted);
        axisDates.setGravity(Gravity.CENTER);
        column.addView(axisDates);
        return scroll;
    }

    private void load(MarketData.TrendRange next) {
        range = next;
        int request = ++generation;
        if (job != null) job.cancel(true);
        for (MarketData.TrendRange option : MarketData.TrendRange.values()) {
            highlight(rangeControls[option.ordinal()], option == range);
        }
        summary.setText("正在加载走势…");
        retry.setVisibility(View.GONE);
        setChartVisible(false);
        String asset = id;
        job = worker.submit(() -> {
            try {
                List<MarketData.TrendPoint> points = MarketData.trend(asset, next);
                runOnUiThread(() -> {
                    if (current(request)) render(points);
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (!current(request)) return;
                    summary.setText("暂时无法加载走势");
                    retry.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    private boolean current(int request) {
        return request == generation && !isFinishing() && !isDestroyed();
    }

    private void render(List<MarketData.TrendPoint> points) {
        if (points.size() < 2) {
            summary.setText("所选时间段内的历史收盘数据不足");
            retry.setVisibility(View.VISIBLE);
            return;
        }
        MarketData.TrendPoint first = points.get(0);
        MarketData.TrendPoint last = points.get(points.size() - 1);
        plot.update(points);
        summary.setText("最近收盘 " + format(last.close) + " · " + dates.format(new Date(last.time)));
        extrema.setText("最低收盘 " + format(plot.low) + "   最高收盘 " + format(plot.high));
        axisDates.setText(dates.format(new Date(first.time)) + " — " + dates.format(new Date(last.time)));
        setChartVisible(true);
    }

    private void setChartVisible(boolean visible) {
        int state = visible ? View.VISIBLE : View.GONE;
        plot.setVisibility(state);
        extrema.setVisibility(state);
        axisDates.setVisibility(state);
    }

    private String format(double price) { return new MarketData.Quote(price, null, 0).priceLabel(id); }

    private void highlight(Button control, boolean selected) {
        control.setSelected(selected);
        control.setTextColor(selected ? (dark ? 0xff18352d : 0xfff2faf4) : ink);
        control.setBackgroundTintList(ColorStateList.valueOf(selected ? green : (dark ? 0xff284638 : 0xffedf2ea)));
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(size);
        row.setTextColor(color);
        row.setPadding(0, dp(4), 0, dp(4));
        return row;
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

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
        private List<MarketData.TrendPoint> points = Collections.emptyList();
        private double low, high;

        Plot() { super(TrendActivity.this); }

        void update(List<MarketData.TrendPoint> values) {
            points = values;
            low = high = values.get(0).close;
            for (MarketData.TrendPoint point : values) {
                low = Math.min(low, point.close);
                high = Math.max(high, point.close);
            }
            setContentDescription(id + " " + range.title + "历史收盘价折线图");
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (points.size() < 2) return;
            int inset = dp(5);
            float width = getWidth() - 2f * inset;
            float height = getHeight() - 2f * inset;
            if (width <= 0 || height <= 0) return;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(line);
            for (int row = 0; row < 3; row++) {
                float y = inset + height * row / 2f;
                canvas.drawLine(inset, y, inset + width, y, paint);
            }
            long start = points.get(0).time;
            long span = points.get(points.size() - 1).time - start;
            graph.reset();
            for (int index = 0; index < points.size(); index++) {
                MarketData.TrendPoint point = points.get(index);
                float x = inset + width * (float) ((point.time - start) / (double) span);
                float fraction = high == low ? .5f : (float) ((point.close - low) / (high - low));
                float y = inset + height * (1 - fraction);
                if (index == 0) graph.moveTo(x, y);
                else graph.lineTo(x, y);
            }
            paint.setColor(green);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(graph, paint);
        }
    }
}
