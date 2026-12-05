package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REMOVE_WIDTH = 72;
    private boolean dark;
    private int paper, ink, muted, cardColor, line, subtle;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService quoteWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService directoryWorker = Executors.newSingleThreadExecutor();
    private final Set<String> updated = new LinkedHashSet<>();
    private final Set<String> attempted = new LinkedHashSet<>();
    private final Runnable tick = () -> refreshQuotes();

    private MarketData data;
    private List<MarketData.Asset> catalog = Collections.emptyList();
    private List<String> watchlist;
    private boolean market;
    private boolean active;
    private boolean busyQuotes;
    private boolean queuedRefresh;
    private boolean busyDirectory;
    private boolean directoryFailed;
    private TextView watchTab, marketTab, count, refresh;
    private EditText search;
    private View help;
    private LinearLayout root;
    private LinearLayout list;
    private int systemTop;
    private ScrollView scroll;
    private WatchlistGestures gestures;

    @Override public void onCreate(Bundle state) {
        dark = DisplayOptions.dark(this);
        setTheme(dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        paper = dark ? 0xff15281f : 0xfff3f5ef;
        ink = dark ? 0xffedf7f0 : 0xff18352d;
        muted = dark ? 0xffbdcfc3 : 0xff586e64;
        cardColor = dark ? 0xff20382c : 0xfffcfdf9;
        line = dark ? 0xff365445 : 0xffd8e3d8;
        subtle = dark ? 0xff2c4a3b : 0xffe5eee6;
        data = new MarketData(this);
        catalog = data.cachedDirectory();
        watchlist = data.watchlist();
        prepareView();
        if (state != null) {
            market = state.getBoolean("market");
            search.setText(state.getString("query", ""));
        }
        redraw();
        refreshDirectory();
    }

    @Override protected void onResume() {
        super.onResume();
        FloatingCardService.appVisible(true, this::applyOverlaySpace);
        FloatingCardService.restoreFromActivity(this);
        applyOverlaySpace();
        if (dark != DisplayOptions.dark(this)) recreate();
        else if (!market) redraw();
    }

    @Override protected void onPause() {
        FloatingCardService.appVisible(false, null);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            applyOverlaySpace();
            AndroidUpdates.focus(this, true);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        refreshQuotes();
    }

    @Override protected void onStop() {
        active = false;
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        AndroidUpdates.activityResult(this, requestCode);
    }

    @Override protected void onDestroy() {
        AndroidUpdates.destroyed(this);
        quoteWorker.shutdownNow();
        directoryWorker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("market", market);
        state.putString("query", search.getText().toString());
        super.onSaveInstanceState(state);
    }

    private void prepareView() {
        root = stack();
        root.setBackgroundColor(paper);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                systemTop = bars.top;
                view.setPadding(dp(20) + bars.left, 0, dp(20) + bars.right,
                        Math.max(bars.bottom, ime.bottom));
                applyOverlaySpace();
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT < 30) root.setPadding(dp(20), dp(10), dp(20), 0);
        if (Build.VERSION.SDK_INT < 35) {
            getWindow().setStatusBarColor(paper);
            getWindow().setNavigationBarColor(paper);
        }
        setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();

        LinearLayout header = row();
        ImageView brand = new ImageView(this);
        brand.setImageResource(R.drawable.island_mark);
        brand.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(brand, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView title = text("Nosce Island", 22, ink, true);
        LinearLayout.LayoutParams titleLayout = new LinearLayout.LayoutParams(0, -2, 1);
        titleLayout.leftMargin = dp(8);
        header.addView(title, titleLayout);
        refresh = button("刷新", false, () -> {
            if (market) refreshDirectory();
            else refreshQuotes();
        });
        header.addView(refresh);
        TextView settings = button("设置", false, () -> startActivity(new Intent(this, SettingsActivity.class)));
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(-2, -2);
        settingsParams.leftMargin = dp(6);
        header.addView(settings, settingsParams);
        root.addView(header);
        label(root, "合约标记价", 13, muted, 4);

        LinearLayout tabs = row();
        watchTab = button("自选", true, () -> switchScreen(false));
        marketTab = button("市场", false, () -> switchScreen(true));
        tabs.addView(watchTab, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, -2, 1);
        second.leftMargin = dp(8);
        tabs.addView(marketTab, second);
        add(root, tabs, 17);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        search.setTextColor(ink);
        search.setHintTextColor(muted);
        search.setHint("搜索代码，例如 CRCL");
        search.setContentDescription("搜索代码");
        search.setPadding(dp(13), 0, dp(13), 0);
        search.setMinHeight(dp(48));
        search.setBackground(surface(cardColor, 11, line));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (market) renderList(true);
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        add(root, search, 12);

        count = text("", 12, muted, false);
        add(root, count, 11);
        scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        list = stack();
        gestures = new WatchlistGestures(list, dp(REMOVE_WIDTH), this::moveAsset, this::toggle);
        list.setPadding(0, dp(9), 0, dp(12));
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        help = button("添加桌面小组件", false, () -> WidgetSetup.show(this));
        LinearLayout.LayoutParams footer = new LinearLayout.LayoutParams(-1, -2);
        footer.bottomMargin = dp(10);
        root.addView(help, footer);
    }

    private void applyOverlaySpace() {
        int reserved = FloatingCardService.isRunning()
                ? dp(FloatingCardService.appClearance(DisplayOptions.overlayStyle(this))) : 0;
        root.setPadding(root.getPaddingLeft(), systemTop + dp(10) + reserved,
                root.getPaddingRight(), root.getPaddingBottom());
    }

    private void switchScreen(boolean showMarket) {
        if (market == showMarket) return;
        gestures.close();
        market = showMarket;
        if (!market) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(search.getWindowToken(), 0);
            search.clearFocus();
        }
        redraw();
        scroll.scrollTo(0, 0);
    }

    private void redraw() {
        styleButton(watchTab, !market);
        styleButton(marketTab, market);
        watchTab.setSelected(!market);
        marketTab.setSelected(market);
        search.setVisibility(market ? View.VISIBLE : View.GONE);
        help.setVisibility(market ? View.GONE : View.VISIBLE);
        refresh.setEnabled(market ? !busyDirectory : !busyQuotes);
        renderList(false);
    }

    private void renderList(boolean resetScroll) {
        if (gestures.interacting()) return;
        int offset = resetScroll ? 0 : scroll.getScrollY();
        list.removeAllViews();
        if (market) {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            int found = 0;
            for (MarketData.Asset asset : catalog) {
                if (!asset.id.toLowerCase(Locale.ROOT).contains(query)
                        && !asset.symbol.toLowerCase(Locale.ROOT).contains(query)) continue;
                if (found < 60) addAsset(asset.id, null);
                found++;
            }
            count.setText(busyDirectory ? "正在更新市场目录…" : directoryFailed
                    ? "目录暂未更新 · 可点刷新" : found + " 个结果");
            if (found == 0 && !busyDirectory) label(list, "没有匹配的市场", 15, muted, 12);
            if (found > 60) label(list, "输入代码可缩小结果范围", 12, muted, 6);
        } else {
            count.setText("我的自选  " + watchlist.size() + " / " + MarketData.WATCH_LIMIT);
            Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
            for (String id : watchlist) addAsset(id, quotes.get(id));
        }
        scroll.post(() -> scroll.scrollTo(0, offset));
    }

    private void addAsset(String id, MarketData.Quote quote) {
        MarketData.Asset asset = new MarketData.Asset(id);
        LinearLayout card = stack();
        card.setPadding(dp(13), dp(9), dp(10), dp(9));
        card.setBackground(surface(cardColor, 14, line));
        card.setForeground(new RippleDrawable(ColorStateList.valueOf(subtle), null,
                surface(Color.WHITE, 14, Color.TRANSPARENT)));
        card.setOnClickListener(view -> startActivity(TrendActivity.intent(this, id)));

        LinearLayout content = row();
        LinearLayout labels = stack();
        label(labels, asset.symbol, 18, ink, 0).setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label(labels, asset.label(), 12, muted, 3);
        content.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        if (!market) {
            LinearLayout price = stack();
            price.setGravity(Gravity.END);
            int color = DisplayOptions.quoteColor(this, quote, dark, ink);
            label(price, quote == null ? "—" : quote.priceLabel(id), 19, color, 0).setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            if (quote != null && quote.change != null) label(price, quote.changeLabel(), 12, color, 2);
            content.addView(price);
        }
        if (market) {
            boolean selected = watchlist.contains(id);
            TextView action = button(selected ? "已选" : "添加", false, () -> toggle(id));
            action.setContentDescription((selected ? "移除 " : "添加 ") + id);
            LinearLayout.LayoutParams actionLayout = new LinearLayout.LayoutParams(-2, -2);
            actionLayout.leftMargin = dp(7);
            content.addView(action, actionLayout);
        }
        card.addView(content);
        if (!market) {
            String status = quote != null && quote.stale() ? "数据暂未更新"
                    : updated.contains(id) ? "已更新"
                    : attempted.contains(id) ? "正在重试" : "正在连接";
            label(card, quote == null ? status : status + " · 收到 " + quote.timeLabel(), 11, muted, 5);
        }
        if (market) {
            add(list, card, 7);
        } else {
            FrameLayout wrapper = new FrameLayout(this);
            TextView delete = text("删除", 14, Color.WHITE, true);
            delete.setGravity(Gravity.CENTER);
            delete.setBackground(surface(0xffad443f, 14, Color.TRANSPARENT));
            wrapper.addView(delete, new FrameLayout.LayoutParams(dp(REMOVE_WIDTH), -1, Gravity.RIGHT));
            wrapper.addView(card, new FrameLayout.LayoutParams(-1, -2));
            gestures.attach(wrapper, card, delete, id, watchlist.size() > 1);
            add(list, wrapper, 7);
        }
    }

    private void toggle(String id) {
        if (watchlist.contains(id)) {
            if (watchlist.size() == 1) {
                toast("请保留至少一个自选");
                return;
            }
            watchlist.remove(id);
            toast("已移除 " + id);
        } else {
            if (watchlist.size() >= MarketData.WATCH_LIMIT) {
                toast("本测试版最多支持 3 个自选");
                return;
            }
            watchlist.add(id);
            toast("已添加 " + id);
        }
        saveSelection();
    }

    private void moveAsset(String id, String target) {
        int source = watchlist.indexOf(id);
        int destination = watchlist.indexOf(target);
        if (source < 0 || destination < 0 || source == destination) return;
        watchlist.remove(source);
        watchlist.add(destination, id);
        saveSelection();
    }

    private void saveSelection() {
        data.saveWatchlist(watchlist);
        WatchWidget.renderAll(this);
        redraw();
        refreshQuotes();
    }

    private void refreshDirectory() {
        if (busyDirectory || isDestroyed()) return;
        busyDirectory = true;
        directoryFailed = false;
        if (market) redraw();
        directoryWorker.execute(() -> {
            List<MarketData.Asset> found;
            try { found = data.refreshDirectory(); }
            catch (Exception error) { found = null; }
            final List<MarketData.Asset> result = found;
            handler.post(() -> {
                if (isDestroyed()) return;
                busyDirectory = false;
                directoryFailed = result == null;
                if (result != null) catalog = result;
                if (market) redraw();
            });
        });
    }

    private void refreshQuotes() {
        if (!active || isDestroyed()) return;
        handler.removeCallbacks(tick);
        if (busyQuotes) {
            queuedRefresh = true;
            return;
        }
        busyQuotes = true;
        refresh.setEnabled(market && !busyDirectory);
        List<String> request = new ArrayList<>(watchlist);
        quoteWorker.execute(() -> {
            Set<String> completed = data.refreshQuotes(request);
            WatchWidget.renderAll(this);
            handler.post(() -> {
                if (isDestroyed()) return;
                busyQuotes = false;
                attempted.addAll(request);
                updated.removeAll(request);
                updated.addAll(completed);
                if (!market) redraw();
                if (!active) return;
                if (queuedRefresh) {
                    queuedRefresh = false;
                    refreshQuotes();
                } else {
                    handler.postDelayed(tick, 8_000);
                }
            });
        });
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout stack() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }
    private TextView label(LinearLayout parent, String value, int size, int color, int top) {
        TextView label = text(value, size, color, false);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.topMargin = dp(top);
        parent.addView(label, params);
        return label;
    }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }
    private TextView button(String value, boolean filled, Runnable action) {
        TextView button = text(value, 14, ink, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(11), dp(4), dp(11), dp(4));
        button.setMinHeight(dp(44));
        button.setMinWidth(dp(44));
        button.setOnClickListener(v -> action.run());
        button.setFocusable(true);
        styleButton(button, filled);
        return button;
    }
    private void styleButton(TextView button, boolean filled) {
        GradientDrawable fill = surface(filled ? ink : subtle, 10, filled ? ink : line);
        button.setTextColor(filled ? (dark ? paper : Color.WHITE) : ink);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3038866f), fill, null));
    }
    private GradientDrawable surface(int color, int radius, int outline) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), outline);
        return shape;
    }
}
