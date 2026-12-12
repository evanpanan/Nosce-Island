package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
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
    private static final long UNDO_TIMEOUT = 8_000;
    private static final String SHOW_SETTINGS = "show_settings";
    private static final String SHOW_MARKET = "show_market";

    private enum Screen { WATCHLIST, MARKET, SETTINGS }

    static Intent settingsIntent(Context context) {
        return new Intent(context, MainActivity.class).putExtra(SHOW_SETTINGS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
    static Intent marketIntent(Context context) {
        return new Intent(context, MainActivity.class).putExtra(SHOW_MARKET, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private IslandUi ui;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService quoteWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService directoryWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService rankingsWorker = Executors.newSingleThreadExecutor();
    private final Runnable tick = () -> refreshQuotes();
    private final Runnable benefitTick = new Runnable() {
        @Override public void run() {
            settingsPanel.refreshBenefits();
            handler.postDelayed(this, 60_000);
        }
    };

    private MarketData data;
    private List<MarketData.Asset> catalog = Collections.emptyList();
    private List<String> watchlist;
    private Screen screen = Screen.WATCHLIST;
    private boolean active;
    private boolean busyQuotes;
    private boolean queuedRefresh;
    private boolean busyDirectory;
    private boolean busyRankings, checkedRankings;
    private boolean watchRefreshQueued, watchRefreshRunning, marketRefreshRequested;
    private boolean directoryFailed;
    private LinearLayout watchTab, marketTab, settingsTab, filters, searchBar, sorting;
    private TextView title, count, refresh, clearSearch, overlayButton, sortSource;
    private final Map<String, QuoteCard> quoteCards = new LinkedHashMap<>();
    private final Map<String, List<Double>> sessionPrices = new LinkedHashMap<>();
    private final Map<String, Long> sessionTimes = new LinkedHashMap<>();
    private String venueFilter = "全部";
    private MarketData.MarketSort marketSort;
    private MarketData.Rankings rankings;
    private EditText search;
    private LinearLayout root;
    private LinearLayout list;
    private ScrollView scroll;
    private FrostedTabBar bottomTabs;
    private PullToRefresh pull, settingsPull;
    private Context localized;
    private SettingsPanel settingsPanel;
    private WatchlistGestures gestures;
    private LinearLayout undoBar;
    private TextView undoMessage;
    private String removedAsset;
    private int removedIndex;
    private final Runnable dismissUndo = this::clearUndo;

    @Override public void onCreate(Bundle state) {
        ui = new IslandUi(this);
        android.content.res.Configuration language = new android.content.res.Configuration(getResources().getConfiguration());
        language.setLocale(IslandLanguage.locale(this));
        localized = createConfigurationContext(language);
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        data = new MarketData(this);
        catalog = data.cachedDirectory();
        rankings = data.cachedRankings();
        String savedSort = DisplayOptions.settings(this).getString("market_sort", "");
        marketSort = "turnover".equals(savedSort) ? MarketData.MarketSort.TURNOVER : MarketData.MarketSort.MARKET_CAP;
        watchlist = data.watchlist();
        if (state != null) {
            screen = Screen.valueOf(state.getString("screen", state.getBoolean("market") ? "MARKET" : "WATCHLIST"));
            venueFilter = state.getString("venue", "全部");
        }
        if (getIntent().getBooleanExtra(SHOW_SETTINGS, false)) {
            screen = Screen.SETTINGS;
            getIntent().removeExtra(SHOW_SETTINGS);
        } else if (getIntent().getBooleanExtra(SHOW_MARKET, false)) {
            screen = Screen.MARKET;
            getIntent().removeExtra(SHOW_MARKET);
        }
        prepareView(state);
        if (state != null) search.setText(state.getString("query", ""));
        redraw();
        refreshDirectory();
        refreshRankings(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(SHOW_SETTINGS, false)) {
            intent.removeExtra(SHOW_SETTINGS);
            switchScreen(Screen.SETTINGS);
        } else if (intent.getBooleanExtra(SHOW_MARKET, false)) {
            intent.removeExtra(SHOW_MARKET);
            switchScreen(Screen.MARKET);
        }
        setIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (ui.dark != DisplayOptions.dark(this)) {
            recreate();
            return;
        }
        FloatingCardService.setVisibilityListener(this::refreshOverlayControls);
        if (!settingsPanel.handlePermissionReturn()) FloatingCardService.restoreFromActivity(this);
        refreshOverlayControls();
        settingsPanel.refreshBenefits();
        if (screen == Screen.WATCHLIST) refreshQuoteViews();
    }

    @Override protected void onPause() {
        FloatingCardService.setVisibilityListener(null);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) AndroidUpdates.focus(this, true);
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        handler.postDelayed(benefitTick, 60_000);
        refreshQuotes();
    }

    @Override protected void onStop() {
        active = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(benefitTick);
        super.onStop();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        AndroidUpdates.activityResult(this, requestCode);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(dismissUndo);
        AndroidUpdates.destroyed(this);
        quoteWorker.shutdownNow();
        directoryWorker.shutdownNow();
        rankingsWorker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen.name());
        settingsPanel.saveState(state);
        state.putString("query", search.getText().toString());
        state.putString("venue", venueFilter);
        super.onSaveInstanceState(state);
    }

    private void prepareView(Bundle state) {
        root = ui.column();
        root.setBackgroundColor(ui.paper);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(ui.dp(16) + bars.left, ui.dp(9) + bars.top,
                        ui.dp(16) + bars.right, Math.max(bars.bottom, ime.bottom));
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

        refresh = ui.button("↻", 24, () -> pull.begin());
        refresh.setContentDescription(IslandLanguage.text(this, "刷新市场"));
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
        search.setHint(IslandLanguage.text(this, "搜索代码，例如 CRCL"));
        search.setContentDescription(IslandLanguage.text(this, "搜索代码"));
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
        clearSearch.setContentDescription(IslandLanguage.text(this, "清除搜索"));
        clearSearch.setBackground(ui.interactive(Color.TRANSPARENT, 14, Color.TRANSPARENT));
        searchBar.addView(clearSearch);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                clearSearch.setVisibility(value.length() == 0 ? View.GONE : View.VISIBLE);
                if (screen == Screen.MARKET) renderList(true);
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        ui.add(root, searchBar, 12);

        filters = ui.row();
        for (String source : new String[]{"全部", "Hyperliquid", "Binance"}) {
            TextView filter = ui.button(IslandLanguage.text(this, source), 12, () -> {
                venueFilter = source;
                styleFilters();
                renderList(true);
            });
            filter.setTag(source);
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-2, -2);
            spacing.rightMargin = ui.dp(6);
            filters.addView(filter, spacing);
        }
        ui.add(root, filters, 7);
        sorting = ui.row();
        for (MarketData.MarketSort sort : MarketData.MarketSort.values()) {
            TextView option = ui.button(IslandLanguage.text(this, sort.label), 13, () -> selectMarketSort(sort));
            option.setTag(sort);
            sorting.addView(option, new LinearLayout.LayoutParams(0, -2, 1));
        }
        ui.add(root, sorting, 5);
        sortSource = ui.text(IslandLanguage.text(this, "加密市值来源 · CoinLore"), 11, ui.secondary, false);
        ui.add(root, sortSource, 4);
        count = ui.text("", 12, ui.secondary, true);
        ui.add(root, count, 12);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        list = ui.column();
        gestures = new WatchlistGestures(list, scroll, ui, this::moveAsset, this::removeFromWatchlist,
                this::refreshQuoteViews);
        list.setPadding(0, ui.dp(3), 0, ui.dp(12));
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        pull = new PullToRefresh(this, scroll, ui, this::requestVisibleRefresh);
        updatePullPage();
        root.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));
        settingsPanel = new SettingsPanel(this, ui, state);
        settingsPull = new PullToRefresh(this, settingsPanel, ui, this::refreshSettings);
        settingsPull.setLabels(IslandLanguage.text(this, "刷新设置"), IslandLanguage.text(this, "正在检查更新"));
        root.addView(settingsPull, new LinearLayout.LayoutParams(-1, 0, 1));

        overlayButton = ui.button("", 16, this::toggleOverlay);
        ui.add(root, overlayButton, 8);
        undoBar = ui.row();
        undoBar.setPadding(ui.dp(14), 0, ui.dp(4), 0);
        undoBar.setBackground(ui.background(ui.tint, 16, ui.border));
        undoBar.setVisibility(View.GONE);
        undoMessage = ui.text("", 14, ui.ink, false);
        undoMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        undoBar.addView(undoMessage, new LinearLayout.LayoutParams(0, -2, 1));
        undoBar.addView(ui.button(IslandLanguage.text(this, "撤销"), 14, this::undoRemove));
        ui.add(root, undoBar, 6);
        bottomTabs = new FrostedTabBar(this, ui);
        watchTab = navItem(bottomTabs, IslandUi.TabIcon.WATCHLIST, IslandLanguage.text(this, "自选"), () -> switchScreen(Screen.WATCHLIST));
        marketTab = navItem(bottomTabs, IslandUi.TabIcon.MARKET, IslandLanguage.text(this, "市场"), () -> switchScreen(Screen.MARKET));
        settingsTab = navItem(bottomTabs, IslandUi.TabIcon.SETTINGS, IslandLanguage.text(this, "设置"), () -> switchScreen(Screen.SETTINGS));
        LinearLayout.LayoutParams navPosition = new LinearLayout.LayoutParams(-1, -2);
        navPosition.setMargins(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(6));
        root.addView(bottomTabs, navPosition);
    }

    private LinearLayout navItem(FrostedTabBar parent, IslandUi.TabIcon icon, String label, Runnable action) {
        LinearLayout tab = ui.column();
        tab.setGravity(Gravity.CENTER);
        tab.setMinimumHeight(ui.dp(54));
        tab.setContentDescription(label);
        tab.setBackground(parent.itemBackground());
        tab.setFocusable(true);
        tab.setOnClickListener(view -> action.run());
        tab.addView(ui.tabIcon(icon), new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        TextView caption = ui.text(label, 12, ui.tabMuted, true);
        caption.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_selected}, {}},
                new int[]{ui.tabInk, ui.tabMuted}));
        caption.setGravity(Gravity.CENTER);
        tab.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, -2, 1);
        position.setMargins(ui.dp(3), 0, ui.dp(3), 0);
        parent.addView(tab, position);
        return tab;
    }

    private void styleFilters() {
        for (int index = 0; index < filters.getChildCount(); index++) {
            TextView item = (TextView) filters.getChildAt(index);
            boolean selected = venueFilter.equals(item.getTag());
            item.setSelected(selected);
            item.setTextColor(selected ? ui.accent : ui.secondary);
            item.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 20,
                    selected ? Color.TRANSPARENT : ui.border));
        }
    }

    private void toggleOverlay() {
        if (FloatingCardService.isRunning()) {
            FloatingCardService.disable(this);
        } else {
            settingsPanel.enableOverlay();
        }
        refreshOverlayControls();
    }

    void refreshOverlayControls() {
        updateOverlayButton();
        settingsPanel.reflectOverlay();
    }

    private void updateOverlayButton() {
        if (overlayButton == null) return;
        boolean running = FloatingCardService.isRunning();
        overlayButton.setText(settingsPanel.overlayControlTitle(running));
        overlayButton.setEnabled(!settingsPanel.overlayPermissionPending());
        overlayButton.setSelected(running);
        overlayButton.setMinHeight(ui.dp(51));
        overlayButton.setTextColor(running ? ui.ink : ui.dark ? 0xff143129 : Color.WHITE);
        overlayButton.setBackground(ui.interactive(running ? ui.tint : ui.accent, 22, Color.TRANSPARENT));
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private void switchScreen(Screen next) {
        if (screen == next) return;
        gestures.close();
        if (next != Screen.MARKET) hideKeyboard();
        screen = next;
        updatePullPage();
        redraw();
        if (next == Screen.MARKET) refreshRankings(false);
        if (next == Screen.SETTINGS) {
            settingsPanel.refreshBenefits();
            AndroidUpdates.check(this, false);
        }
        if (next != Screen.SETTINGS) scroll.scrollTo(0, 0);
    }

    private void redraw() {
        boolean market = screen == Screen.MARKET;
        boolean settings = screen == Screen.SETTINGS;
        watchTab.setSelected(screen == Screen.WATCHLIST);
        marketTab.setSelected(market);
        settingsTab.setSelected(settings);
        bottomTabs.select(screen.ordinal());
        title.setText(settings ? IslandLanguage.text(this, "设置") : market ? IslandLanguage.text(this, "市场") : IslandLanguage.text(this, "自选"));
        refresh.setVisibility(market ? View.VISIBLE : View.GONE);
        overlayButton.setVisibility(screen == Screen.WATCHLIST ? View.VISIBLE : View.GONE);
        updateOverlayButton();
        searchBar.setVisibility(market ? View.VISIBLE : View.GONE);
        clearSearch.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        filters.setVisibility(market ? View.VISIBLE : View.GONE);
        sorting.setVisibility(market ? View.VISIBLE : View.GONE);
        sortSource.setVisibility(market && marketSort == MarketData.MarketSort.MARKET_CAP ? View.VISIBLE : View.GONE);
        count.setVisibility(settings ? View.GONE : View.VISIBLE);
        pull.setVisibility(settings ? View.GONE : View.VISIBLE);
        settingsPull.setVisibility(settings ? View.VISIBLE : View.GONE);
        styleFilters();
        updateRefreshButton();
        if (!settings) renderList(false);
    }

    private void refreshSettings() {
        settingsPanel.refreshBenefits();
        AndroidUpdates.refresh(this, success -> {
            if (!isDestroyed()) settingsPull.finish(success);
        });
    }

    void reflectAvailableUpdate() {
        if (settingsPanel != null) settingsPanel.reflectAvailableUpdate();
    }

    private void updateRefreshButton() {
        refresh.setEnabled(!marketRefreshRequested);
        refresh.setAlpha(marketRefreshRequested ? .55f : 1f);
    }

    private void renderList(boolean resetScroll) {
        if (gestures.interacting()) return;
        int offset = resetScroll ? 0 : scroll.getScrollY();
        list.removeAllViews();
        quoteCards.clear();
        if (screen == Screen.MARKET) {
            renderMarket();
        } else {
            count.setText(IslandLanguage.text(this, "我的自选  ") + watchlist.size() + " / " + BenefitClient.watchLimit(this));
            if (watchlist.isEmpty()) ui.add(list, ui.button(IslandLanguage.text(this, "去市场添加自选"), 16, () -> switchScreen(Screen.MARKET)), 10);
            for (int index = 0; index < watchlist.size(); index++) {
                addQuoteCard(watchlist.get(index), index == 0);
            }
            refreshQuoteViews();
        }
        scroll.post(() -> scroll.scrollTo(0, offset));
    }

    private void renderMarket() {
        for (int index = 0; index < sorting.getChildCount(); index++) {
            TextView option = (TextView) sorting.getChildAt(index);
            boolean selected = option.getTag() == marketSort;
            option.setSelected(selected);
            option.setTextColor(selected ? ui.accent : ui.secondary);
            option.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 14, Color.TRANSPARENT));
        }
        sortSource.setVisibility(marketSort == MarketData.MarketSort.MARKET_CAP ? View.VISIBLE : View.GONE);
        if (!rankings.hasValues(marketSort)) {
            boolean loading = busyRankings || !checkedRankings;
            count.setText(IslandLanguage.text(this, loading ? "正在加载排名…" : "排名暂不可用"));
            if (!loading) ui.add(list, ui.button(IslandLanguage.text(this, "重试"), 14,
                    () -> refreshRankings(true)), 8);
            return;
        }
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<MarketData.Asset> results = new ArrayList<>();
        for (MarketData.Asset asset : catalog) {
            if ("Binance".equals(venueFilter) && !MarketData.isBinance(asset.id)) continue;
            if ("Hyperliquid".equals(venueFilter) && MarketData.isBinance(asset.id)) continue;
            if (asset.id.toLowerCase(Locale.ROOT).contains(query) || asset.symbol.toLowerCase(Locale.ROOT).contains(query)) {
                results.add(asset);
            }
        }
        results.sort(Comparator.comparingDouble((MarketData.Asset asset) -> rankings.value(asset, marketSort))
                .reversed().thenComparingInt(asset -> matchRank(asset, query))
                .thenComparing(asset -> asset.symbol).thenComparing(asset -> asset.id));
        count.setText(busyDirectory ? IslandLanguage.text(this, "正在更新市场目录…") : directoryFailed
                ? IslandLanguage.text(this, "目录暂未更新 · 可点刷新") : results.size() + IslandLanguage.text(this, " 个结果"));
        int displayCount = Math.min(60, results.size());
        for (int index = 0; index < displayCount; index++) addMarketRow(results.get(index));
        if (results.isEmpty() && !busyDirectory) {
            TextView empty = ui.text(IslandLanguage.text(this, "没有匹配的市场"), 16, ui.secondary, true);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(36), 0, ui.dp(28));
            ui.add(list, empty, 6);
        }
        if (results.size() > displayCount) {
            ui.add(list, ui.text(IslandLanguage.text(this, "输入代码可缩小结果范围"), 12, ui.secondary, false), 10);
        }
    }

    private void selectMarketSort(MarketData.MarketSort sort) {
        if (marketSort == sort) return;
        marketSort = sort;
        DisplayOptions.settings(this).edit().putString("market_sort", marketSort.key).apply();
        renderList(true);
        if (!rankings.hasValues(sort)) refreshRankings(false);
    }

    private int matchRank(MarketData.Asset asset, String query) {
        String symbol = asset.symbol.toLowerCase(Locale.ROOT);
        if (query.equals(symbol) || query.equalsIgnoreCase(asset.id)) return 0;
        return symbol.startsWith(query) ? 1 : 2;
    }

    private LinearLayout assetIdentity(MarketData.Asset asset, int coinSize, boolean showVenue) {
        LinearLayout identity = ui.row();
        identity.addView(ui.coin(asset, coinSize));
        LinearLayout description = ui.column();
        description.setPadding(ui.dp(9), 0, ui.dp(5), 0);
        description.addView(ui.text(asset.symbol, 18, ui.ink, true));
        TextView venue = ui.text(showVenue ? asset.label(this) : IslandLanguage.text(this, "永续合约"), 11, ui.secondary, false);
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
        LinearLayout identity = assetIdentity(asset, 34, true);
        identity.setMinimumHeight(ui.dp(44));
        identity.setBackground(ui.interactive(Color.TRANSPARENT, 12, Color.TRANSPARENT));
        identity.setOnClickListener(view -> openTrend(asset.id));
        card.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        TextView rankValue = ui.text(rankings.label(asset, marketSort, IslandLanguage.locale(this)), 11, ui.secondary, false);
        rankValue.setGravity(Gravity.END);
        rankValue.setPadding(0, 0, ui.dp(6), 0);
        card.addView(rankValue);
        boolean selected = watchlist.contains(asset.id);
        TextView action = ui.button(selected ? "✓" : "+", 20, () -> toggle(asset.id));
        action.setContentDescription((selected ? IslandLanguage.text(this, "移除 ") : IslandLanguage.text(this, "添加 ")) + asset.id);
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
        header.addView(assetIdentity(asset, 35, false), new LinearLayout.LayoutParams(0, -2, 1));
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
            TextView pin = ui.text(IslandLanguage.text(this, "悬浮卡片"), 11, ui.secondary, false);
            ui.add(card, pin, 9);
        }
        LinearLayout plot = ui.column();
        QuoteSparkline chart = new QuoteSparkline();
        plot.addView(chart, new LinearLayout.LayoutParams(-1, ui.dp(37)));
        TextView sampled = ui.text(IslandLanguage.text(this, "本次浏览"), 10, ui.secondary, false);
        sampled.setGravity(Gravity.END);
        plot.addView(sampled);
        plot.setVisibility(View.GONE);
        ui.add(card, plot, 9);

        ui.add(card, ui.text(MarketData.source(id), 11, ui.secondary, false), 9);
        quoteCards.put(id, new QuoteCard(amount, change, plot, chart));

        FrameLayout wrapper = new FrameLayout(this);
        TextView delete = ui.text(IslandLanguage.text(this, "删除"), 14, Color.WHITE, true);
        delete.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        delete.setPadding(0, 0, ui.dp(14), 0);
        delete.setBackground(ui.background(0xffa2403c, 22, Color.TRANSPARENT));
        delete.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        delete.setVisibility(View.INVISIBLE);
        wrapper.addView(delete, new FrameLayout.LayoutParams(-1, -1));
        wrapper.addView(card, new FrameLayout.LayoutParams(-1, -2));
        gestures.attach(wrapper, card, delete, id);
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
        if (quoteCards.isEmpty() || gestures.dragging()) return;
        Map<String, MarketData.Quote> quotes = data.cachedQuotes(watchlist);
        for (Map.Entry<String, QuoteCard> entry : quoteCards.entrySet()) {
            String id = entry.getKey();
            QuoteCard card = entry.getValue();
            MarketData.Quote quote = quotes.get(id);
            int color = DisplayOptions.quoteColor(this, quote, ui.dark, ui.ink);
            card.amount.setText(quote == null ? "—" : quote.priceLabel(id));
            card.amount.setTextColor(DisplayOptions.changeColor(this, quote == null ? null : quote.movement, ui.dark, ui.ink));
            card.change.setTextColor(color);
            card.change.setText(quote == null ? "" : quote.changeLabel());
            card.change.setVisibility(quote != null && quote.change != null ? View.VISIBLE : View.GONE);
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
            setContentDescription(IslandLanguage.text(MainActivity.this, "本次浏览期间采集的价格走势"));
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
        final TextView amount, change;
        final View plot;
        final QuoteSparkline chart;

        QuoteCard(TextView amount, TextView change, View plot, QuoteSparkline chart) {
            this.amount = amount;
            this.change = change;
            this.plot = plot;
            this.chart = chart;
        }
    }

    private void toggle(String id) {
        if (watchlist.contains(id)) {
            removeFromWatchlist(id);
            return;
        }
        if (watchlist.size() >= BenefitClient.watchLimit(this)) {
            toast(IslandLanguage.text(this, "自选已满，请先移除一项"));
            return;
        }
        if (id.equals(removedAsset)) clearUndo();
        watchlist.add(id);
        toast(IslandLanguage.text(this, "已添加 ") + id);
        saveSelection();
    }

    private void removeFromWatchlist(String id) {
        int index = watchlist.indexOf(id);
        if (index < 0) return;
        watchlist.remove(index);
        saveSelection();
        removedAsset = id;
        removedIndex = index;
        undoMessage.setText(IslandLanguage.text(this, "已删除 ") + new MarketData.Asset(id).symbol);
        undoBar.setVisibility(View.VISIBLE);
        handler.removeCallbacks(dismissUndo);
        handler.postDelayed(dismissUndo, UNDO_TIMEOUT);
    }

    private void undoRemove() {
        if (removedAsset == null) return;
        if (watchlist.size() >= BenefitClient.watchLimit(this)) {
            toast(IslandLanguage.text(this, "自选已满，请先移除一项"));
            return;
        }
        watchlist.add(Math.min(removedIndex, watchlist.size()), removedAsset);
        clearUndo();
        saveSelection();
    }

    private void clearUndo() {
        handler.removeCallbacks(dismissUndo);
        removedAsset = null;
        undoBar.setVisibility(View.GONE);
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
        watchlist = data.watchlist();
        sessionPrices.keySet().retainAll(watchlist);
        sessionTimes.keySet().retainAll(watchlist);
        WatchWidget.renderAll(this);
        redraw();
        refreshQuotes();
    }

    void applyBenefitAccess() {
        List<String> updated = data.watchlist();
        if (!watchlist.equals(updated)) {
            watchlist = updated;
            sessionPrices.keySet().retainAll(watchlist);
            sessionTimes.keySet().retainAll(watchlist);
            clearUndo();
            WatchWidget.renderAll(this);
        }
        redraw();
        if (screen == Screen.WATCHLIST) refreshQuotes();
    }

    private void updatePullPage() {
        boolean market = screen == Screen.MARKET;
        pull.setLabels(market ? IslandLanguage.text(this, "刷新市场") : localized.getString(R.string.refresh_quotes),
                market ? IslandLanguage.text(this, "正在更新市场目录…") : localized.getString(R.string.refreshing_quotes));
        pull.showPage(market ? marketRefreshRequested
                : screen == Screen.WATCHLIST && (watchRefreshRunning || watchRefreshQueued));
    }

    private void requestVisibleRefresh() {
        if (screen == Screen.MARKET) {
            marketRefreshRequested = true;
            updateRefreshButton();
            refreshDirectory();
            refreshRankings(true);
        } else if (screen == Screen.WATCHLIST) {
            watchRefreshQueued = true;
            refreshQuotes();
        }
    }

    private void refreshDirectory() {
        if (busyDirectory || isDestroyed()) return;
        busyDirectory = true;
        directoryFailed = false;
        if (screen == Screen.MARKET) redraw();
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
                boolean manual = marketRefreshRequested;
                marketRefreshRequested = false;
                if (screen == Screen.MARKET) {
                    redraw();
                    if (manual) pull.finish(!directoryFailed);
                }
            });
        });
    }

    private void refreshRankings(boolean force) {
        if (busyRankings || isDestroyed()) return;
        if (!force && rankings.recentFor(300) && rankings.hasValues(MarketData.MarketSort.MARKET_CAP)
                && rankings.hasValues(MarketData.MarketSort.TURNOVER)) return;
        busyRankings = true;
        if (screen == Screen.MARKET && !rankings.hasValues(marketSort)) renderList(false);
        rankingsWorker.execute(() -> {
            MarketData.Rankings snapshot = data.refreshRankings(force);
            handler.post(() -> {
                if (isDestroyed()) return;
                busyRankings = false;
                checkedRankings = true;
                rankings = snapshot;
                if (screen == Screen.MARKET) renderList(false);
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
        queuedRefresh = false;
        busyQuotes = true;
        boolean manual = watchRefreshQueued;
        watchRefreshQueued = false;
        watchRefreshRunning = manual;
        List<String> request = new ArrayList<>(watchlist);
        quoteWorker.execute(() -> {
            Set<String> completed = data.refreshQuotes(request);
            WatchWidget.renderAll(this);
            handler.post(() -> {
                if (isDestroyed()) return;
                busyQuotes = false;
                collectSessionSamples(completed);
                watchRefreshRunning = false;
                if (screen == Screen.WATCHLIST) {
                    refreshQuoteViews();
                    if (manual) pull.finish(request.isEmpty() || !completed.isEmpty());
                }
                if (!active) return;
                if (queuedRefresh) {
                    refreshQuotes();
                } else {
                    handler.postDelayed(tick, 8_000);
                }
            });
        });
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
