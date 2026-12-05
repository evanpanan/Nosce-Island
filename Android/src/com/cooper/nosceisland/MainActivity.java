package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REMOVE_WIDTH = 72;
    private IslandUi ui;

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
    private LinearLayout watchTab, marketTab, filters, searchBar;
    private TextView title, count, refresh, info, addAsset, clearSearch, overlayButton;
    private final Map<String, QuoteCard> quoteCards = new LinkedHashMap<>();
    private final Map<String, List<Double>> sessionPrices = new LinkedHashMap<>();
    private final Map<String, Long> sessionTimes = new LinkedHashMap<>();
    private String venueFilter = "全部";
    private EditText search;
    private LinearLayout root;
    private LinearLayout list;
    private int systemTop;
    private int systemRight;
    private ScrollView scroll;
    private WatchlistGestures gestures;

    @Override public void onCreate(Bundle state) {
        ui = new IslandUi(this);
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        data = new MarketData(this);
        catalog = data.cachedDirectory();
        watchlist = data.watchlist();
        prepareView();
        if (state != null) {
            market = state.getBoolean("market");
            venueFilter = state.getString("venue", "全部");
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
        if (ui.dark != DisplayOptions.dark(this)) recreate();
        else if (!market) refreshQuoteViews();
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
        state.putString("venue", venueFilter);
        super.onSaveInstanceState(state);
    }

    private void prepareView() {
        root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                systemTop = bars.top;
                systemRight = bars.right;
                view.setPadding(ui.dp(16) + bars.left, 0, ui.dp(16) + bars.right, Math.max(bars.bottom, ime.bottom));
                applyOverlaySpace();
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT < 30) root.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), 0);
        if (Build.VERSION.SDK_INT < 35) {
            getWindow().setStatusBarColor(ui.paper);
            getWindow().setNavigationBarColor(ui.paper);
        }
        setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();

        LinearLayout heading = ui.row();
        title = ui.text("", 34, ui.ink, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        info = ui.button("ⓘ", 22, this::showQuoteInfo);
        info.setContentDescription("行情与更新说明");
        heading.addView(info);
        addAsset = ui.button("+", 24, () -> switchScreen(true));
        addAsset.setContentDescription("添加自选");
        LinearLayout.LayoutParams addPosition = new LinearLayout.LayoutParams(-2, -2);
        addPosition.leftMargin = ui.dp(5);
        heading.addView(addAsset, addPosition);
        refresh = ui.button("↻", 24, this::refreshDirectory);
        refresh.setContentDescription("刷新市场");
        heading.addView(refresh);
        ui.add(root, heading, 6);

        searchBar = ui.row();
        searchBar.setPadding(ui.dp(12), 0, ui.dp(4), 0);
        searchBar.setBackground(ui.background(ui.surface, 15, ui.border));
        TextView searchIcon = ui.text("⌕", 24, ui.secondary, false);
        searchIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBar.addView(searchIcon);
        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.secondary);
        search.setHint("搜索代码，例如 CRCL");
        search.setContentDescription("搜索代码");
        search.setBackground(null);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(ui.dp(9), 0, 0, 0);
        search.setMinHeight(ui.dp(50));
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            return true;
        });
        searchBar.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        clearSearch = ui.button("×", 21, () -> search.setText(""));
        clearSearch.setContentDescription("清除搜索");
        clearSearch.setBackground(ui.interactive(Color.TRANSPARENT, 14, Color.TRANSPARENT));
        searchBar.addView(clearSearch);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                clearSearch.setVisibility(value.length() == 0 ? View.GONE : View.VISIBLE);
                if (market) renderList(true);
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        ui.add(root, searchBar, 12);

        filters = ui.row();
        for (String source : new String[]{"全部", "Hyperliquid", "Binance"}) {
            TextView filter = ui.button(source, 12, () -> {
                venueFilter = source;
                styleFilters();
                renderList(true);
            });
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-2, -2);
            spacing.rightMargin = ui.dp(6);
            filters.addView(filter, spacing);
        }
        ui.add(root, filters, 7);
        count = ui.text("", 12, ui.secondary, true);
        ui.add(root, count, 12);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        list = ui.column();
        gestures = new WatchlistGestures(list, ui.dp(REMOVE_WIDTH), this::moveAsset, this::toggle);
        list.setPadding(0, ui.dp(3), 0, ui.dp(12));
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        overlayButton = ui.button("", 16, this::toggleOverlay);
        ui.add(root, overlayButton, 8);
        LinearLayout nav = ui.row();
        nav.setPadding(0, ui.dp(3), 0, ui.dp(3));
        nav.setBackground(ui.background(ui.surface, 28, ui.border));
        watchTab = navItem(nav, IslandUi.TabIcon.WATCHLIST, "自选", () -> switchScreen(false));
        marketTab = navItem(nav, IslandUi.TabIcon.MARKET, "市场", () -> switchScreen(true));
        navItem(nav, IslandUi.TabIcon.SETTINGS, "设置", this::openSettings);
        LinearLayout.LayoutParams navPosition = new LinearLayout.LayoutParams(-1, -2);
        navPosition.setMargins(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(6));
        root.addView(nav, navPosition);
    }

    private LinearLayout navItem(LinearLayout parent, IslandUi.TabIcon icon, String label, Runnable action) {
        LinearLayout tab = ui.column();
        tab.setGravity(Gravity.CENTER);
        tab.setMinimumHeight(ui.dp(54));
        tab.setContentDescription(label);
        tab.setFocusable(true);
        tab.setOnClickListener(view -> action.run());
        tab.addView(ui.tabIcon(icon), new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        TextView caption = ui.text(label, 12, ui.ink, true);
        caption.setGravity(Gravity.CENTER);
        tab.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, -2, 1);
        position.setMargins(ui.dp(5), 0, ui.dp(5), 0);
        parent.addView(tab, position);
        styleTab(tab, false);
        return tab;
    }

    private void styleTab(LinearLayout tab, boolean selected) {
        tab.setSelected(selected);
        tab.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 24, Color.TRANSPARENT));
    }

    private void styleFilters() {
        for (int index = 0; index < filters.getChildCount(); index++) {
            TextView item = (TextView) filters.getChildAt(index);
            boolean selected = item.getText().toString().equals(venueFilter);
            item.setSelected(selected);
            item.setTextColor(selected ? ui.accent : ui.secondary);
            item.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 20,
                    selected ? Color.TRANSPARENT : ui.border));
        }
    }

    private void showQuoteInfo() {
        new AlertDialog.Builder(this).setTitle("行情与更新")
                .setMessage("自选显示合约标记价，涨跌为近 24 小时。走势使用历史成交收盘价。")
                .setPositiveButton("完成", null)
                .setNeutralButton("刷新行情", (dialog, button) -> refreshQuotes())
                .show();
    }

    private void toggleOverlay() {
        if (FloatingCardService.isRunning()) {
            FloatingCardService.disable(this);
        } else if (android.provider.Settings.canDrawOverlays(this)) {
            DisplayOptions.setOverlayEnabled(this, true);
            if (!FloatingCardService.startFromActivity(this)) {
                DisplayOptions.setOverlayEnabled(this, false);
                toast("无法开启悬浮卡片，请检查悬浮窗权限");
            }
        } else {
            startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.ASK_OVERLAY, true));
        }
        updateOverlayButton();
    }

    private void updateOverlayButton() {
        if (overlayButton == null) return;
        boolean running = FloatingCardService.isRunning();
        overlayButton.setText(running ? "隐藏悬浮卡片" : "显示悬浮卡片");
        overlayButton.setSelected(running);
        overlayButton.setMinHeight(ui.dp(51));
        overlayButton.setTextColor(running ? ui.ink : ui.dark ? 0xff143129 : Color.WHITE);
        overlayButton.setBackground(ui.interactive(running ? ui.tint : ui.accent, 22, Color.TRANSPARENT));
    }

    private void openSettings() {
        hideKeyboard();
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private void applyOverlaySpace() {
        int top = ui.dp(FloatingCardService.appTopClearance());
        int side = ui.dp(FloatingCardService.appSideClearance());
        root.setPadding(root.getPaddingLeft(), systemTop + ui.dp(9) + top,
                ui.dp(16) + systemRight + side, root.getPaddingBottom());
        updateOverlayButton();
    }

    private void switchScreen(boolean showMarket) {
        if (market == showMarket) return;
        gestures.close();
        market = showMarket;
        if (!market) hideKeyboard();
        redraw();
        scroll.scrollTo(0, 0);
    }

    private void redraw() {
        styleTab(watchTab, !market);
        styleTab(marketTab, market);
        title.setText(market ? "市场" : "自选");
        info.setVisibility(market ? View.GONE : View.VISIBLE);
        addAsset.setVisibility(market ? View.GONE : View.VISIBLE);
        refresh.setVisibility(market ? View.VISIBLE : View.GONE);
        overlayButton.setVisibility(market ? View.GONE : View.VISIBLE);
        updateOverlayButton();
        searchBar.setVisibility(market ? View.VISIBLE : View.GONE);
        clearSearch.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        filters.setVisibility(market ? View.VISIBLE : View.GONE);
        styleFilters();
        updateRefreshButton();
        renderList(false);
    }

    private void updateRefreshButton() {
        boolean busy = market ? busyDirectory : busyQuotes;
        refresh.setEnabled(!busy);
        refresh.setAlpha(busy ? .55f : 1f);
    }

    private void renderList(boolean resetScroll) {
        if (gestures.interacting()) return;
        int offset = resetScroll ? 0 : scroll.getScrollY();
        list.removeAllViews();
        quoteCards.clear();
        if (market) {
            renderMarket();
        } else {
            count.setText("我的自选  " + watchlist.size() + " / " + MarketData.WATCH_LIMIT);
            for (int index = 0; index < watchlist.size(); index++) {
                addQuoteCard(watchlist.get(index), index == 0);
            }
            refreshQuoteViews();
        }
        scroll.post(() -> scroll.scrollTo(0, offset));
    }

    private void renderMarket() {
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<MarketData.Asset> results = new ArrayList<>();
        for (MarketData.Asset asset : catalog) {
            if ("Binance".equals(venueFilter) && !MarketData.isBinance(asset.id)) continue;
            if ("Hyperliquid".equals(venueFilter) && MarketData.isBinance(asset.id)) continue;
            if (asset.id.toLowerCase(Locale.ROOT).contains(query) || asset.symbol.toLowerCase(Locale.ROOT).contains(query)) {
                results.add(asset);
            }
        }
        if (!query.isEmpty()) results.sort(Comparator.comparingInt(asset -> matchRank(asset, query)));
        count.setText(busyDirectory ? "正在更新市场目录…" : directoryFailed
                ? "目录暂未更新 · 可点刷新" : results.size() + " 个结果");
        int displayCount = Math.min(60, results.size());
        for (int index = 0; index < displayCount; index++) addMarketRow(results.get(index));
        if (results.isEmpty() && !busyDirectory) {
            TextView empty = ui.text("没有匹配的市场", 16, ui.secondary, true);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(36), 0, ui.dp(28));
            ui.add(list, empty, 6);
        }
        if (results.size() > displayCount) {
            ui.add(list, ui.text("输入代码可缩小结果范围", 12, ui.secondary, false), 10);
        }
    }

    private int matchRank(MarketData.Asset asset, String query) {
        String symbol = asset.symbol.toLowerCase(Locale.ROOT);
        if (query.equals(symbol) || query.equalsIgnoreCase(asset.id)) return 0;
        return symbol.startsWith(query) ? 1 : 2;
    }

    private LinearLayout assetIdentity(MarketData.Asset asset, int coinSize) {
        LinearLayout identity = ui.row();
        identity.addView(ui.coin(asset.symbol, coinSize));
        LinearLayout description = ui.column();
        description.setPadding(ui.dp(9), 0, ui.dp(5), 0);
        description.addView(ui.text(asset.symbol, 18, ui.ink, true));
        TextView venue = ui.text(asset.label(), 11, ui.secondary, false);
        venue.setMaxLines(2);
        venue.setEllipsize(TextUtils.TruncateAt.END);
        description.addView(venue);
        identity.addView(description, new LinearLayout.LayoutParams(0, -2, 1));
        return identity;
    }

    private void addMarketRow(MarketData.Asset asset) {
        LinearLayout card = ui.row();
        card.setPadding(ui.dp(11), ui.dp(6), ui.dp(7), ui.dp(6));
        card.setBackground(ui.background(ui.surface, 16, ui.border));
        LinearLayout identity = assetIdentity(asset, 34);
        identity.setMinimumHeight(ui.dp(44));
        identity.setBackground(ui.interactive(Color.TRANSPARENT, 12, Color.TRANSPARENT));
        identity.setOnClickListener(view -> openTrend(asset.id));
        card.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        boolean selected = watchlist.contains(asset.id);
        TextView action = ui.button(selected ? "✓" : "+", 20, () -> toggle(asset.id));
        action.setContentDescription((selected ? "移除 " : "添加 ") + asset.id);
        action.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 14, ui.border));
        card.addView(action);
        ui.add(list, card, 7);
    }

    private void openTrend(String id) {
        hideKeyboard();
        startActivity(TrendActivity.intent(this, id));
    }

    private void addQuoteCard(String id, boolean first) {
        MarketData.Asset asset = new MarketData.Asset(id);
        LinearLayout card = ui.column();
        int padding = ui.dp(15);
        card.setPadding(padding, padding, padding, padding);
        card.setBackground(ui.interactive(ui.surface, 22, ui.border));
        card.setOnClickListener(view -> openTrend(id));

        LinearLayout header = ui.row();
        header.addView(assetIdentity(asset, 35), new LinearLayout.LayoutParams(0, -2, 1));
        TextView amount = ui.text("—", 20, ui.ink, true);
        amount.setGravity(Gravity.END);
        amount.setMaxWidth(ui.dp(148));
        amount.setMaxLines(2);
        TextView change = ui.text("", 12, ui.secondary, false);
        LinearLayout figures = ui.column();
        figures.setGravity(Gravity.END);
        figures.addView(amount);
        figures.addView(change);
        header.addView(figures);
        card.addView(header);

        if (first) {
            TextView pin = ui.text("悬浮卡片", 11, ui.secondary, false);
            ui.add(card, pin, 9);
        }
        LinearLayout plot = ui.column();
        QuoteSparkline chart = new QuoteSparkline();
        plot.addView(chart, new LinearLayout.LayoutParams(-1, ui.dp(37)));
        TextView sampled = ui.text("本次浏览", 10, ui.secondary, false);
        sampled.setGravity(Gravity.END);
        plot.addView(sampled);
        plot.setVisibility(View.GONE);
        ui.add(card, plot, 9);

        TextView status = ui.text("", 11, ui.secondary, false);
        ui.add(card, status, 9);
        quoteCards.put(id, new QuoteCard(amount, change, status, plot, chart));

        FrameLayout wrapper = new FrameLayout(this);
        TextView delete = ui.text("删除", 14, Color.WHITE, true);
        delete.setGravity(Gravity.CENTER);
        delete.setBackground(ui.interactive(0xffa2403c, 20, Color.TRANSPARENT));
        wrapper.addView(delete, new FrameLayout.LayoutParams(ui.dp(REMOVE_WIDTH), -1, Gravity.RIGHT));
        wrapper.addView(card, new FrameLayout.LayoutParams(-1, -2));
        gestures.attach(wrapper, card, delete, id, watchlist.size() > 1);
        ui.add(list, wrapper, 8);
    }

    private void collectSessionSamples(Set<String> completed) {
        if (completed.isEmpty()) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(completed);
        for (String id : watchlist) {
            MarketData.Quote quote = quotes.get(id);
            if (quote == null || quote.receivedAt <= sessionTimes.getOrDefault(id, 0L)) continue;
            sessionTimes.put(id, quote.receivedAt);
            List<Double> prices = sessionPrices.computeIfAbsent(id, k -> new ArrayList<>());
            prices.add(quote.price);
            if (prices.size() > 90) prices.remove(0);
        }
    }

    private void refreshQuoteViews() {
        if (quoteCards.isEmpty()) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
        for (Map.Entry<String, QuoteCard> entry : quoteCards.entrySet()) {
            String id = entry.getKey();
            QuoteCard card = entry.getValue();
            MarketData.Quote quote = quotes.get(id);
            int color = DisplayOptions.quoteColor(this, quote, ui.dark, ui.ink);
            card.amount.setText(quote == null ? "—" : quote.priceLabel(id));
            card.amount.setTextColor(color);
            card.change.setTextColor(color);
            card.change.setText(quote == null ? "" : quote.changeLabel());
            card.change.setVisibility(quote != null && quote.change != null ? View.VISIBLE : View.GONE);
            boolean fresh = quote != null && !quote.stale() && updated.contains(id);
            String status = quote != null && quote.stale() ? "数据暂未更新"
                    : fresh ? "已更新"
                    : attempted.contains(id) ? "正在重试" : "正在连接";
            card.status.setTextColor(fresh ? ui.accent : ui.secondary);
            card.status.setText(quote == null ? status : status + "  ·  收到 " + quote.timeLabel());
            List<Double> prices = sessionPrices.get(id);
            if (prices != null && prices.size() > 1) {
                card.chart.update(prices, quote == null || quote.change == null ? ui.accent : color);
                if (!gestures.interacting()) card.plot.setVisibility(View.VISIBLE);
            }
        }
    }

    private final class QuoteSparkline extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path line = new Path();
        private List<Double> values = Collections.emptyList();

        QuoteSparkline() {
            super(MainActivity.this);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setContentDescription("本次浏览期间采集的价格走势");
        }

        void update(List<Double> prices, int color) {
            values = prices;
            paint.setColor(color);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (values.size() < 2) return;
            double low = Collections.min(values), high = Collections.max(values);
            float inset = ui.dp(3);
            line.reset();
            for (int index = 0; index < values.size(); index++) {
                float x = inset + (getWidth() - 2 * inset) * index / (values.size() - 1);
                float fraction = high == low ? .5f : (float) ((values.get(index) - low) / (high - low));
                float y = inset + (getHeight() - 2 * inset) * (1 - fraction);
                if (index == 0) line.moveTo(x, y);
                else line.lineTo(x, y);
            }
            canvas.drawPath(line, paint);
        }
    }

    private static final class QuoteCard {
        final TextView amount, change, status;
        final View plot;
        final QuoteSparkline chart;

        QuoteCard(TextView amount, TextView change, TextView status, View plot, QuoteSparkline chart) {
            this.amount = amount;
            this.change = change;
            this.status = status;
            this.plot = plot;
            this.chart = chart;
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
        sessionPrices.keySet().retainAll(watchlist);
        sessionTimes.keySet().retainAll(watchlist);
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
        updateRefreshButton();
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
                collectSessionSamples(completed);
                if (!market) refreshQuoteViews();
                updateRefreshButton();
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
}
