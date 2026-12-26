package com.cooper.nosceisland;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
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
    private final ExecutorService stockDirectoryWorker = Executors.newSingleThreadExecutor();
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
    private boolean watchRefreshQueued, watchRefreshRunning, marketRefreshRequested, refreshingStocks;
    private boolean directoryFailed;
    private LinearLayout watchTab, marketTab, settingsTab, filters, searchBar, sorting, marketInfo;
    private TextView title, count, clearSearch, overlayButton, sortSource, addAsset;
    private MarketBreadthHeader breadth;
    private Map<String, MarketData.Quote> quotes = Collections.emptyMap();
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener quoteListener = (preferences, key) -> {
        if (MarketData.QUOTES_KEY.equals(key) && active && screen == Screen.WATCHLIST) readSnapshot();
    };
    private final Map<String, QuoteCard> quoteCards = new LinkedHashMap<>();
    private final Set<String> reconnectingQuotes = new java.util.HashSet<>();
    private final Runnable refreshVisiblePrices = this::refreshQuoteViews;
    private final Runnable expireQuotes = () -> {
        updateBreadth();
        refreshQuoteViews();
    };
    private boolean online = true;
    private List<MarketData.Asset> stocks = Collections.emptyList();
    private Map<String, String> companyNames = Collections.emptyMap();
    private Set<String> quotedStocks = Collections.emptySet();
    private boolean loadingStocks, checkedStocks;
    private final ExecutorService stockRankWorker = Executors.newSingleThreadExecutor();
    private StockRankings stockRanks;
    private String rankKey;
    private volatile int rankGeneration;
    private long lastRankingLoad;
    private boolean loadingPage, failedPage;

    private void loadStockPage(int page, boolean force) {
        boolean hk = "港股".equals(venueFilter);
        MarketData.MarketSort sort = marketSort;
        String key = StockRankings.key(hk, sort);
        if (!key.equals(rankKey)) stockRanks = null;
        rankKey = key;
        loadingPage = true;
        failedPage = false;
        int generation = ++rankGeneration;
        stockRankWorker.execute(() -> {
            if (generation != rankGeneration) return;
            StockRankings result = null;
            try { result = StockRankings.read(this, hk, sort, page, force); }
            catch (java.io.IOException | org.json.JSONException ignored) { }
            StockRankings received = result;
            handler.post(() -> {
                if (isDestroyed() || generation != rankGeneration) return;
                loadingPage = false;
                failedPage = received == null;
                lastRankingLoad = android.os.SystemClock.elapsedRealtime();
                if (!failedPage) stockRanks = received;
                if (screen == Screen.MARKET && stockMarket()) renderList(!failedPage && !force);
                if (marketRefreshRequested && refreshingStocks) {
                    marketRefreshRequested = false;
                    pull.finish(!failedPage);
                }
            });
        });
    }

    private void stockPage(int page) {
        loadStockPage(page, false);
        renderList(false);
    }

    private boolean stockMarket() { return "港股".equals(venueFilter) || "美股".equals(venueFilter); }

    private void loadStocks() {
        if (loadingStocks) return;
        loadingStocks = true;
        stockDirectoryWorker.execute(() -> {
            Map<String, String> names = companyNames.isEmpty() ? StockFeed.directory(this) : companyNames;
            Map<String, MarketData.Asset> merged = new LinkedHashMap<>();
            for (String id : names.keySet()) merged.put(id, new MarketData.Asset(id));
            List<MarketData.Asset> offline = new ArrayList<>(merged.values());
            handler.post(() -> {
                if (isDestroyed() || !companyNames.isEmpty()) return;
                companyNames = names;
                stocks = offline;
                if (screen == Screen.MARKET && (stockMarket() || "全部".equals(venueFilter))) renderList(false);
            });
            Set<String> supported = new java.util.HashSet<>();
            boolean loaded = false;
            try {
                for (MarketData.Asset asset : new StockFeed(new BenefitClient(this)).catalog()) {
                    supported.add(asset.id);
                    merged.put(asset.id, asset);
                }
                loaded = true;
            } catch (java.io.IOException | org.json.JSONException ignored) { }
            final List<MarketData.Asset> received = loaded ? new ArrayList<>(merged.values()) : null;
            handler.post(() -> {
                if (isDestroyed()) return;
                if (received != null) stocks = received;
                quotedStocks = supported;
                loadingStocks = false;
                checkedStocks = true;
                if (screen == Screen.MARKET && (stockMarket() || "全部".equals(venueFilter))) renderList(false);
            });
        });
    }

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
        if (state == null) handleInvite(getIntent());
        if (state != null) search.setText(state.getString("query", ""));
        redraw();
        refreshDirectory();
        refreshRankings(false);
    }

    private void handleInvite(Intent intent) {
        android.net.Uri url = intent.getData();
        String code = null;
        if (url != null && "nosceisland".equals(url.getScheme()) && "invite".equals(url.getHost())) {
            code = url.getLastPathSegment();
            intent.setData(null);
        }
        registerOpen(code);
    }

    void registerOpen(String raw) {
        String code = raw == null ? null : raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (code != null && !code.matches("[0-9a-f]{12}")) {
            toast(IslandLanguage.text(this, "邀请码无效或本机不符合条件。"));
            return;
        }
        BenefitClient.WORKER.execute(() -> {
            String message;
            String state = null;
            try {
                state = new BenefitClient(this).registerOpen(code);
                message = BenefitClient.invitationNotice(state == null ? "" : state);
            } catch (Exception error) {
                int status = error instanceof BenefitClient.Failure ? ((BenefitClient.Failure) error).status : 0;
                message = status == 400 || status == 409 || status == 422
                        ? "邀请码无效或本机不符合条件。" : "权益服务暂不可用，请稍后重试。";
            }
            String result = message != null ? message : "权益服务暂不可用，请稍后重试。";
            boolean pending = "pending".equals(state);
            if (code != null) runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                if (pending) switchScreen(Screen.SETTINGS);
                toast(IslandLanguage.text(this, result));
            });
        });
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleInvite(intent);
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
        if (screen == Screen.WATCHLIST) readSnapshot();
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
        scheduleVisiblePrices();
        data.observe(quoteListener);
        handler.postDelayed(benefitTick, 60_000);
        refreshQuotes();
    }

    @Override protected void onStop() {
        active = false;
        data.stopObserving(quoteListener);
        handler.removeCallbacks(expireQuotes);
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
        stockDirectoryWorker.shutdownNow();
        rankingsWorker.shutdownNow();
        stockRankWorker.shutdownNow();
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
        root.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), 0);
        if (Build.VERSION.SDK_INT < 35) {
            getWindow().setStatusBarColor(ui.paper);
            getWindow().setNavigationBarColor(ui.paper);
        }
        setContentView(root);
        root.post(root::requestApplyInsets);
        root.setFocusableInTouchMode(true);
        root.requestFocus();

        LinearLayout heading = ui.row();
        title = ui.bold("", 31, ui.ink);
        title.setMaxLines(1);
        title.setAutoSizeTextTypeUniformWithConfiguration(18, 31, 1, TypedValue.COMPLEX_UNIT_SP);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        addAsset = ui.button("+", 24, () -> switchScreen(Screen.MARKET));
        addAsset.setContentDescription(IslandLanguage.text(this, "去市场添加自选"));
        addAsset.setTextColor(ui.accent);
        addAsset.setBackground(ui.interactive(ui.tint, 22, Color.TRANSPARENT));
        heading.addView(addAsset, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        ui.add(root, heading, 2);
        breadth = new MarketBreadthHeader(this, ui);
        ui.add(root, breadth, 12);

        searchBar = ui.row();
        searchBar.setPadding(ui.dp(12), 0, ui.dp(4), 0);
        searchBar.setBackground(ui.background(ui.surface, 14, ui.border));
        View searchIcon = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(ui.secondary);
                paint.setStrokeWidth(ui.dp(2));
                paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawCircle(ui.dp(8), ui.dp(8), ui.dp(6), paint);
                canvas.drawLine(ui.dp(13), ui.dp(13), ui.dp(18), ui.dp(18), paint);
            }
        };
        searchIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBar.addView(searchIcon, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(15);
        search.setTextColor(ui.ink);
        search.setHintTextColor(ui.secondary);
        search.setHint(IslandLanguage.text(this, "搜索代码，例如 CRCL"));
        search.setContentDescription(IslandLanguage.text(this, "搜索代码"));
        search.setBackground(null);
        search.setOnFocusChangeListener((view, focused) ->
                searchBar.setBackground(ui.background(ui.surface, 14, focused ? ui.accent : ui.border)));
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(ui.dp(9), 0, 0, 0);
        search.setMinHeight(ui.dp(46));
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
        for (String source : new String[]{"全部", "Hyperliquid", "Binance", "OKX", "美股", "港股"}) {
            TextView filter = ui.button(IslandLanguage.text(this, source), 13, () -> {
                if (source.equals(venueFilter)) return;
                venueFilter = source;
                styleFilters();
                renderList(true);
            });
            if ("美股".equals(source) || "港股".equals(source))
                filter.setText("zh".equals(IslandLanguage.code(this)) ? source : "美股".equals(source) ? "US" : "HK");
            filter.setMaxLines(1);
            filter.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP);
            filter.setTag(source);
            filter.setPadding(ui.dp(4), 0, ui.dp(4), 0);
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(0, ui.dp(40), "Hyperliquid".equals(source) ? 1.65f : "Binance".equals(source) ? 1.3f : .9f);
            filters.addView(filter, spacing);
        }
        ui.add(root, filters, 7);
        sorting = ui.row();
        for (MarketData.MarketSort sort : MarketData.MarketSort.values()) {
            TextView option = ui.button(IslandLanguage.text(this, sort.label), 14, () -> selectMarketSort(sort));
            option.setTag(sort);
            option.setBackground(ui.interactive(Color.TRANSPARENT, 10, Color.TRANSPARENT));
            sorting.addView(option, new LinearLayout.LayoutParams(0, -2, 1));
        }
        ui.add(root, sorting, 3);
        marketInfo = ui.row();
        count = ui.text("", 12, ui.secondary, true);
        marketInfo.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        sortSource = ui.text(IslandLanguage.text(this, "加密市值来源 · CoinLore"), 11, ui.secondary, false);
        sortSource.setMaxWidth(ui.dp(160));
        sortSource.setGravity(Gravity.END);
        marketInfo.addView(sortSource);
        ui.add(root, marketInfo, 7);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, ui.dp(10), 0, ui.dp(12));
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        list = ui.column();
        gestures = new WatchlistGestures(list, scroll, ui, this::moveAsset, this::removeFromWatchlist, this::toggleFloating,
                this::refreshQuoteViews);
        list.setBackground(ui.background(ui.surface, 16, Color.TRANSPARENT));
        list.setClipToOutline(true);
        GradientDrawable divider = ui.background(ui.border, 0, Color.TRANSPARENT);
        divider.setSize(1, Math.max(1, ui.dp(1) / 2));
        list.setDividerDrawable(new InsetDrawable(divider, ui.dp(14), 0, ui.dp(14), 0));
        list.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        scroll.setOnScrollChangeListener((view, x, y, previousX, previousY) -> scheduleVisiblePrices());
        list.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> scheduleVisiblePrices());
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
        navPosition.setMargins(0, ui.dp(10), 0, ui.dp(8));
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
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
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
            item.setBackground(ui.interactive(selected ? ui.tint : Color.TRANSPARENT, 21, Color.TRANSPARENT));
        }
    }

    private void toggleFloating(String id) {
        if (!watchlist.contains(id) || settingsPanel.overlayPermissionPending()) return;
        if (!FloatingCardService.isRunning()) {
            settingsPanel.enableOverlay(id);
            return;
        }
        List<String> visible = FloatingCardService.displayedAssets();
        if (visible.remove(id)) {
            if (visible.isEmpty()) {
                FloatingCardService.disable(this);
                return;
            }
        } else {
            int limit = BenefitClient.floatingLimit(this);
            if (limit == 1) visible.clear();
            if (visible.size() >= limit) {
                toast(localized.getString(R.string.float_limit));
                return;
            }
            visible.add(id);
        }
        // Keep exactly the selected assets visible. Never reorder or remove favorites.
        Set<String> hidden = new java.util.LinkedHashSet<>(watchlist);
        hidden.removeAll(visible);
        data.saveHiddenFloating(hidden);
        refreshOverlayControls();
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
        updateFloatingBadges();
    }

    private void updateFloatingBadges() {
        List<String> visible = FloatingCardService.displayedAssets();
        for (Map.Entry<String, QuoteCard> entry : quoteCards.entrySet()) {
            QuoteCard card = entry.getValue();
            boolean active = visible.contains(entry.getKey());
            card.badge.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            card.action.setText(localized.getString(active ? R.string.float_remove : R.string.float_add));
            if (Build.VERSION.SDK_INT >= 30) {
                card.card.setStateDescription(active ? localized.getString(R.string.float_active) : null);
            }
        }
    }

    private void updateOverlayButton() {
        if (overlayButton == null) return;
        boolean running = FloatingCardService.isRunning();
        overlayButton.setText(settingsPanel.overlayControlTitle(running));
        overlayButton.setEnabled(!settingsPanel.overlayPermissionPending());
        overlayButton.setSelected(running);
        overlayButton.setMinHeight(ui.dp(48));
        overlayButton.setTextColor(running ? ui.accent : ui.dark ? ui.paper : Color.WHITE);
        overlayButton.setBackground(ui.interactive(running ? ui.tint : ui.accent, 15, Color.TRANSPARENT));
    }

    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private void switchScreen(Screen next) {
        if (screen == next) return;
        handler.removeCallbacks(expireQuotes);
        gestures.close();
        if (next != Screen.MARKET) hideKeyboard();
        screen = next;
        updatePullPage();
        redraw();
        if (next == Screen.MARKET) {
            if (!stockMarket()) refreshRankings(false);
            else if (!loadingPage && (failedPage || android.os.SystemClock.elapsedRealtime() - lastRankingLoad >= 300000)) {
                loadStockPage(1, false);
            }
        }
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
        addAsset.setVisibility(screen == Screen.WATCHLIST ? View.VISIBLE : View.GONE);
        breadth.setVisibility(screen == Screen.WATCHLIST ? View.VISIBLE : View.GONE);
        overlayButton.setVisibility(screen == Screen.WATCHLIST ? View.VISIBLE : View.GONE);
        updateOverlayButton();
        searchBar.setVisibility(market ? View.VISIBLE : View.GONE);
        clearSearch.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
        filters.setVisibility(market ? View.VISIBLE : View.GONE);
        sorting.setVisibility(market ? View.VISIBLE : View.GONE);
        sortSource.setVisibility(market && marketSort == MarketData.MarketSort.MARKET_CAP ? View.VISIBLE : View.GONE);
        marketInfo.setVisibility(market ? View.VISIBLE : View.GONE);
        pull.setVisibility(settings ? View.GONE : View.VISIBLE);
        settingsPull.setVisibility(settings ? View.VISIBLE : View.GONE);
        styleFilters();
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

    private void renderList(boolean resetScroll) {
        if (gestures.interacting()) return;
        int offset = resetScroll ? 0 : scroll.getScrollY();
        list.removeAllViews();
        quoteCards.clear();
        if (screen == Screen.MARKET) {
            renderMarket();
        } else {
            readSnapshot();
            if (watchlist.isEmpty()) ui.add(list, ui.button(IslandLanguage.text(this, "去市场添加自选"), 16, () -> switchScreen(Screen.MARKET)), 10);
            for (String id : watchlist) addWatchlistRow(id);
            updateFloatingBadges();
        }
        scroll.post(() -> {
            scroll.scrollTo(0, offset);
            refreshQuoteViews();
        });
    }

    private void renderMarket() {
        boolean cash = stockMarket();
        if (cash && !StockRankings.key("港股".equals(venueFilter), marketSort).equals(rankKey)) loadStockPage(1, false);
        boolean all = "全部".equals(venueFilter);
        if ((cash || (all && search.length() > 0)) && !checkedStocks) loadStocks();
        for (int index = 0; index < sorting.getChildCount(); index++) {
            TextView option = (TextView) sorting.getChildAt(index);
            MarketData.MarketSort optionSort = (MarketData.MarketSort) option.getTag();
            option.setText(IslandLanguage.text(this, cash && optionSort == MarketData.MarketSort.TURNOVER ? "成交额" : optionSort.label));
            boolean selected = optionSort == marketSort;
            option.setSelected(selected);
            option.setTextColor(selected ? ui.ink : ui.secondary);
            GradientDrawable indicator = ui.background(selected ? ui.accent : Color.TRANSPARENT, 2, Color.TRANSPARENT);
            indicator.setBounds(0, 0, ui.dp(36), ui.dp(3));
            option.setCompoundDrawables(null, null, null, indicator);
        }
        sortSource.setText(cash ? "Eastmoney" : IslandLanguage.text(this, "加密市值来源 · CoinLore"));
        sortSource.setVisibility(cash || marketSort == MarketData.MarketSort.MARKET_CAP ? View.VISIBLE : View.GONE);
        if (cash && search.getText().toString().trim().isEmpty() && stockRanks == null) {
            count.setText(IslandLanguage.text(this, loadingPage ? "正在加载排名…" : "排名暂不可用"));
            if (!loadingPage) ui.add(list, ui.button(IslandLanguage.text(this, "重试"), 14, () -> stockPage(1)), 8);
            return;
        }
        if (!cash && !(all && search.length() > 0) && !rankings.hasValues(marketSort)) {
            boolean loading = busyRankings || !checkedRankings;
            count.setText(IslandLanguage.text(this, loading ? "正在加载排名…" : "排名暂不可用"));
            if (!loading) ui.add(list, ui.button(IslandLanguage.text(this, "重试"), 14,
                    () -> refreshRankings(true)), 8);
            return;
        }
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String usQuery = query.endsWith(".us") && query.length() > 3 ? query.substring(0, query.length() - 3) : query;
        List<MarketData.Asset> results = new ArrayList<>();
        List<MarketData.Asset> candidates = cash ? stocks : catalog;
        if (cash && stockRanks != null) {
            Map<String, MarketData.Asset> combined = new LinkedHashMap<>();
            for (String id : stockRanks.names.keySet()) combined.put(id, new MarketData.Asset(id));
            if (!query.isEmpty()) for (MarketData.Asset item : stocks) combined.putIfAbsent(item.id, item);
            candidates = new ArrayList<>(combined.values());
        }
        if (all && !stocks.isEmpty() && !query.isEmpty()) {
            candidates = new ArrayList<>(catalog);
            candidates.addAll(stocks);
        }
        for (MarketData.Asset asset : candidates) {
            if (cash && StockFeed.isHK(asset.id) != "港股".equals(venueFilter)) continue;
            if ("Binance".equals(venueFilter) && !MarketData.isBinance(asset.id)) continue;
            if ("OKX".equals(venueFilter) && !MarketData.isOKX(asset.id)) continue;
            if ("Hyperliquid".equals(venueFilter) && (MarketData.isBinance(asset.id) || MarketData.isOKX(asset.id))) continue;
            if (cash && stockRanks != null && stockRanks.names.getOrDefault(asset.id, "").toLowerCase(Locale.ROOT).contains(query)
                    && stockRanks.names.containsKey(asset.id)) {
                results.add(asset);
                continue;
            }
            if (StockFeed.isStock(asset.id) && !StockFeed.isHK(asset.id)) {
                if (usQuery.isEmpty() || asset.id.toLowerCase(Locale.ROOT).contains(usQuery)
                        || companyNames.getOrDefault(asset.id, "").toLowerCase(Locale.ROOT).contains(usQuery)) results.add(asset);
                continue;
            }
            if ((StockFeed.isHK(asset.id) && asset.symbol.replaceFirst("^0+", "")
                    .equals(query.replaceFirst("[.]hk$", "").replaceFirst("^0+", "")))
                    || asset.id.toLowerCase(Locale.ROOT).contains(query) || asset.symbol.toLowerCase(Locale.ROOT).contains(query)) {
                results.add(asset);
            }
        }
        String hkCode = YahooEquities.hkCode(query);
        if ((all || "港股".equals(venueFilter)) && hkCode != null &&
                results.stream().noneMatch(asset -> StockFeed.isHK(asset.id) && hkCode.equals(YahooEquities.hkCode(asset.symbol)))) {
            results.add(new MarketData.Asset("stock:HKEX:" + hkCode));
        }
        MarketData.Rankings metrics = cash && stockRanks != null ? stockRanks.metrics : rankings;
        Comparator<MarketData.Asset> order = Comparator.comparingDouble(
                (MarketData.Asset asset) -> metrics.value(asset, marketSort)).reversed();
        if ((cash || all) && !query.isEmpty()) {
            String exact = cash && hkCode != null ? hkCode : usQuery;
            order = Comparator.comparingInt((MarketData.Asset asset) -> matchRank(asset, exact)).thenComparing(order);
        }
        results.sort(order.thenComparing(asset -> asset.symbol).thenComparing(asset -> asset.id));
        if (cash && results.isEmpty() && (query.isEmpty() || stocks.isEmpty() || ("港股".equals(venueFilter) && stocks.stream().noneMatch(a -> StockFeed.isHK(a.id))))) {
            count.setText(IslandLanguage.text(this, loadingStocks ? "正在更新市场目录…" : "股票行情暂不可用"));
            return;
        }
        String total = results.size() == 1 ? IslandLanguage.text(this, "1 个结果")
                : results.size() + IslandLanguage.text(this, " 个结果");
        count.setText(cash || (all && !query.isEmpty()) ? total : busyDirectory ? IslandLanguage.text(this, "正在更新市场目录…") : directoryFailed
                ? IslandLanguage.text(this, "目录暂未更新 · 可点刷新") : total);
        boolean paged = cash && query.isEmpty() && stockRanks != null;
        int displayCount = paged ? results.size() : Math.min(60, results.size());
        for (int index = 0; index < displayCount; index++) addMarketRow(results.get(index));
        if (results.isEmpty() && !busyDirectory) {
            TextView empty = ui.text(IslandLanguage.text(this, "没有匹配的市场"), 16, ui.secondary, true);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, ui.dp(36), 0, ui.dp(28));
            ui.add(list, empty, 6);
        }
        if (paged) {
            int page = stockRanks.page;
            if (loadingPage || failedPage) count.setText(IslandLanguage.text(this, loadingPage ? "正在加载排名…" : "排名暂不可用"));
            LinearLayout buttons = ui.row();
            TextView previous = ui.button(IslandLanguage.text(this, "上一页"), 14, () -> stockPage(page - 1));
            TextView next = ui.button(IslandLanguage.text(this, "下一页"), 14, () -> stockPage(page + 1));
            previous.setEnabled(!loadingPage && page > 1);
            next.setEnabled(!loadingPage && stockRanks.more);
            buttons.addView(previous, new LinearLayout.LayoutParams(0, -2, 1));
            buttons.addView(ui.text("  " + page + "  ", 13, ui.secondary, true));
            buttons.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
            ui.add(list, buttons, 8);
        }
        if (results.size() > displayCount) {
            TextView hint = ui.text(IslandLanguage.text(this, "输入代码可缩小结果范围"), 12, ui.secondary, false);
            hint.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            ui.add(list, hint, 0);
        }
    }

    private void selectMarketSort(MarketData.MarketSort sort) {
        if (marketSort == sort) return;
        marketSort = sort;
        DisplayOptions.settings(this).edit().putString("market_sort", marketSort.key).apply();
        renderList(true);
        if (!stockMarket() && !rankings.hasValues(sort)) refreshRankings(false);
    }

    private int matchRank(MarketData.Asset asset, String query) {
        String symbol = asset.symbol.toLowerCase(Locale.ROOT);
        if (query.equals(symbol) || query.equalsIgnoreCase(asset.id)) return 0;
        return symbol.startsWith(query) ? 1 : 2;
    }

    private LinearLayout assetIdentity(MarketData.Asset asset, int coinSize, TextView quoteSource) {
        boolean showVenue = quoteSource == null;
        LinearLayout identity = ui.row();
        identity.addView(ui.coin(asset, coinSize));
        LinearLayout description = ui.column();
        description.setPadding(ui.dp(9), 0, ui.dp(5), 0);
        TextView ticker = ui.bold(asset.symbol, 17, ui.ink);
        ticker.setMaxLines(2);
        ticker.setEllipsize(TextUtils.TruncateAt.END);
        description.addView(ticker);
        String descriptionText = showVenue ? asset.label(this)
                : PersonalEquities.supports(this, asset.id) ? PersonalEquities.SOURCE
                : MarketData.source(asset.id);
        String company = companyNames.get(asset.id);
        if (showVenue && stockMarket() && stockRanks != null && (company == null || "zh".equals(IslandLanguage.code(this))))
            company = stockRanks.names.getOrDefault(asset.id, company);
        if (showVenue && company != null) descriptionText = company + " · " + descriptionText;
        TextView venue = showVenue ? ui.text("", 11, ui.secondary, false) : quoteSource;
        venue.setText(descriptionText);
        venue.setMaxLines(2);
        venue.setEllipsize(TextUtils.TruncateAt.END);
        description.addView(venue);
        identity.addView(description, new LinearLayout.LayoutParams(0, -2, 1));
        return identity;
    }

    private void addMarketRow(MarketData.Asset asset) {
        LinearLayout card = ui.row();
        card.setPadding(ui.dp(12), ui.dp(8), ui.dp(8), ui.dp(8));
        card.setBackground(ui.interactive(ui.surface, 0, Color.TRANSPARENT));
        card.setOnClickListener(view -> openTrend(asset.id));
        LinearLayout identity = assetIdentity(asset, 34, null);
        card.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        boolean unavailable = companyNames.containsKey(asset.id) && !quotedStocks.contains(asset.id);
        TextView rankValue = unavailable ? ui.text(IslandLanguage.text(this, YahooEquities.supports(asset.id) ? "查看行情" : "暂无报价"), 12, ui.secondary, false)
                : ui.numeric(StockFeed.isStock(asset.id) ? (StockFeed.isHK(asset.id) ? "HKD" : "USD")
                    : rankings.label(asset, marketSort, IslandLanguage.locale(this)), 13, ui.ink, true);
        if (stockMarket() && stockRanks != null && stockRanks.metrics.value(asset, marketSort) >= 0) {
            rankValue = ui.numeric(stockRanks.metrics.label(asset, marketSort, IslandLanguage.locale(this)), 13, ui.ink, true);
        }
        rankValue.setMaxWidth(ui.dp(120));
        rankValue.setGravity(Gravity.END);
        rankValue.setPadding(0, 0, ui.dp(6), 0);
        card.addView(rankValue);
        boolean selected = watchlist.contains(asset.id);
        TextView action = ui.button(selected ? "✓" : "+", 20, () -> toggle(asset.id));
        action.setContentDescription((selected ? IslandLanguage.text(this, "移除 ") : IslandLanguage.text(this, "添加 ")) + asset.id);
        action.setTextColor(selected ? ui.accent : ui.ink);
        action.setBackground(ui.interactive(selected ? ui.tint : ui.paper, 22, Color.TRANSPARENT));
        action.setSelected(selected);
        card.addView(action);
        ui.add(list, card, 0);
    }

    private void openTrend(String id) {
        hideKeyboard();
        startActivity(TrendActivity.intent(this, id));
    }

    private View floatingBadge() {
        View badge = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                canvas.scale(getWidth() / 18f, getHeight() / 18f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(ui.surface);
                canvas.drawCircle(9, 9, 9, paint);
                paint.setColor(0xff007960);
                canvas.drawCircle(9, 9, 7.5f, paint);
                paint.setColor(Color.WHITE);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.2f);
                canvas.drawRoundRect(4.6f, 5.7f, 13.4f, 12.3f, 1.2f, 1.2f, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(8.6f, 8.6f, 12, 11, .5f, .5f, paint);
            }
        };
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return badge;
    }

    private void addWatchlistRow(String id) {
        MarketData.Asset asset = new MarketData.Asset(id);
        LinearLayout card = ui.row();
        card.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(10));
        card.setMinimumHeight(ui.dp(70));
        card.setBackground(ui.interactive(ui.surface, 0, Color.TRANSPARENT));
        card.setOnClickListener(view -> openTrend(id));
        TextView quoteSource = ui.text("", 11, ui.secondary, false);
        LinearLayout identity = assetIdentity(asset, 36, quoteSource);
        card.addView(identity, new LinearLayout.LayoutParams(0, -2, .47f));

        TextView amount = ui.numeric("—", 18, ui.ink, true);
        amount.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        amount.setMaxLines(1);
        amount.setAutoSizeTextTypeUniformWithConfiguration(11, 18, 1, TypedValue.COMPLEX_UNIT_SP);
        TextView change = ui.numeric("", 12, ui.secondary, false);
        change.setGravity(Gravity.END);
        change.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
        change.setMaxWidth(ui.dp(154));
        LinearLayout figures = ui.column();
        figures.setGravity(Gravity.END);
        // A stable price column prevents an initial dash (or short 24h badge)
        // constraining the measured width when the first live quote arrives.
        figures.addView(amount, new LinearLayout.LayoutParams(-1,
                Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 25, getResources().getDisplayMetrics()))));
        LinearLayout.LayoutParams changePosition = new LinearLayout.LayoutParams(-2, -2);
        changePosition.topMargin = ui.dp(3);
        figures.addView(change, changePosition);
        card.addView(figures, new LinearLayout.LayoutParams(0, -2, .53f));

        FrameLayout wrapper = new FrameLayout(this);
        TextView delete = ui.text(IslandLanguage.text(this, "删除"), 14, Color.WHITE, true);
        delete.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        delete.setPadding(0, 0, ui.dp(14), 0);
        delete.setBackground(ui.background(0xffc63755, 15, Color.TRANSPARENT));
        delete.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        delete.setVisibility(View.INVISIBLE);
        wrapper.addView(delete, new FrameLayout.LayoutParams(-1, -1));
        wrapper.addView(card, new FrameLayout.LayoutParams(-1, -2));
        TextView action = ui.text("", 13, Color.WHITE, true);
        action.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        action.setPadding(ui.dp(10), 0, 0, 0);
        action.setBackground(ui.background(0xff007960, 15, Color.TRANSPARENT));
        action.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        action.setVisibility(View.INVISIBLE);
        wrapper.addView(action, 0, new FrameLayout.LayoutParams(-1, -1));
        View badge = floatingBadge();
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        position.leftMargin = ui.dp(6);
        position.bottomMargin = ui.dp(16);
        wrapper.addView(badge, position);
        gestures.attach(wrapper, card, delete, action, badge, id);
        ui.add(list, wrapper, 0);
        QuoteCard binding = new QuoteCard(wrapper, amount, change, quoteSource, card, badge, action);
        quoteCards.put(id, binding);
    }

    private void scheduleVisiblePrices() {
        scroll.removeCallbacks(refreshVisiblePrices);
        scroll.postOnAnimation(refreshVisiblePrices);
    }

    // Decode the shared snapshot once per update. Scrolling only binds newly visible rows.
    private void readSnapshot() {
        quotes = data.cachedQuotes(watchlist);
        updateBreadth();
        refreshQuoteViews();
    }

    private void updateBreadth() {
        handler.removeCallbacks(expireQuotes);
        long expiresIn = Long.MAX_VALUE;
        int up = 0, down = 0;
        if (online) {
            for (Map.Entry<String, MarketData.Quote> entry : quotes.entrySet()) {
                MarketData.Quote quote = entry.getValue();
                long remaining = quote.freshnessRemainingMs();
                if (remaining <= 0 || reconnectingQuotes.contains(entry.getKey())) continue;
                expiresIn = Math.min(expiresIn, remaining);
                if (StockFeed.isStock(entry.getKey()) || quote.change == null) continue;
                if (quote.change > 0) up++;
                else if (quote.change < 0) down++;
            }
        }
        breadth.show(watchlist.size(), up, down);
        if (active && expiresIn != Long.MAX_VALUE) handler.postDelayed(expireQuotes, expiresIn);
    }

    private void refreshQuoteViews() {
        if (!active) return;
        if (screen != Screen.WATCHLIST || quoteCards.isEmpty() || gestures.dragging()
                || scroll.getHeight() == 0) return;
        int top = scroll.getScrollY() - ui.dp(140);
        int bottom = scroll.getScrollY() + scroll.getHeight() + ui.dp(140);
        for (Map.Entry<String, QuoteCard> entry : quoteCards.entrySet()) {
            QuoteCard card = entry.getValue();
            View row = card.row;
            if (row.getHeight() == 0 || row.getBottom() < top || row.getTop() > bottom) {
                continue;
            }
            String id = entry.getKey();
            MarketData.Quote quote = quotes.get(id);
            boolean reconnecting = !online || reconnectingQuotes.contains(id);
            boolean stale = quote != null && quote.stale();
            if (card.bound && card.quote == quote && card.reconnecting == reconnecting && card.stale == stale) continue;
            card.bound = true;
            card.quote = quote;
            if (YahooEquities.supports(id) && !PersonalEquities.supports(this, id)) {
                setQuoteText(card.venue, quote == null ? MarketData.source(id) : quote.stockSource, ui.secondary);
            }
            card.reconnecting = reconnecting;
            card.stale = stale;
            String status = quote == null && StockFeed.isStock(id) ? IslandLanguage.text(this, "暂无报价") : MarketData.quoteStatus(this, quote, reconnecting);
            String price = quote == null ? "—" : quote.priceLabel(id);
            String change = status != null ? status : StockFeed.isStock(id)
                    ? quote.stockChange(this) : quote.change != null ? quote.changeLabel() : "";
            setQuoteText(card.amount, price, DisplayOptions.changeColor(this,
                    quote == null ? null : quote.movement, ui.dark, ui.ink));
            int color = status == null ? DisplayOptions.quoteColor(this, quote, ui.dark, ui.ink) : ui.secondary;
            if (card.chipColor != color) {
                card.chipColor = color;
                card.change.setBackground(ui.chip(color));
            }
            setQuoteText(card.change, change, color);
            int visibility = change.isEmpty() ? View.INVISIBLE : View.VISIBLE;
            if (card.change.getVisibility() != visibility) card.change.setVisibility(visibility);
        }
    }

    private static void setQuoteText(TextView view, String text, int color) {
        if (!text.contentEquals(view.getText())) view.setText(text);
        if (view.getCurrentTextColor() != color) view.setTextColor(color);
    }

    private static final class QuoteCard {
        final View row, card, badge;
        final TextView amount, change, venue, action;
        MarketData.Quote quote;
        boolean bound, reconnecting, stale;
        int chipColor;

        QuoteCard(View row, TextView amount, TextView change, TextView venue, View card, View badge, TextView action) {
            this.card = card;
            this.badge = badge;
            this.action = action;
            this.venue = venue;
            this.row = row;
            this.amount = amount;
            this.change = change;
        }
    }

    private void toggle(String id) {
        if (watchlist.contains(id)) {
            removeFromWatchlist(id);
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

    private String watchAccount;
    private boolean syncingWatchlist, watchlistDirty;

    void bindWatchlist(String account) {
        SharedPreferences prefs = getSharedPreferences("market", MODE_PRIVATE);
        String previous = prefs.getString("watchOwner", null);
        watchAccount = account;
        if (!TextUtils.equals(previous, account)) {
            SharedPreferences.Editor edit = prefs.edit().putString("watchOwner", account).remove("watchBase");
            if (previous == null) edit.putString("watchGuest", new JSONArray(watchlist).toString());
            if (previous != null || prefs.contains("watchGuest")) {
                String initial = new JSONArray(Collections.singletonList("BTC")).toString();
                edit.putString(MarketData.WATCHLIST_KEY,
                        account == null ? prefs.getString("watchGuest", initial) : initial);
            }
            edit.apply();
        }
        syncWatchlist();
    }

    private void syncWatchlist() {
        final String account = watchAccount;
        if (account == null) return;
        if (syncingWatchlist) { watchlistDirty = true; return; }
        SharedPreferences prefs = getSharedPreferences("market", MODE_PRIVATE);
        String baseline = prefs.getString("watchBase", null);
        List<String> local = data.watchlist();
        JSONArray items = new JSONArray();
        for (String id : local) items.put(MarketData.isBinance(id) || MarketData.isOKX(id) || StockFeed.isStock(id) ? id : "hl:" + id);
        syncingWatchlist = true;
        BenefitClient.WORKER.execute(() -> {
            try {
                JSONArray remote = new BenefitClient(this).syncWatchlist(account, baseline, items);
                List<String> next = new ArrayList<>();
                for (int i = 0; i < remote.length(); i++) {
                    String id = remote.getString(i);
                    next.add(id.startsWith("hl:") ? id.substring(3) : id);
                }
                handler.post(() -> {
                    if (isDestroyed() || !account.equals(watchAccount) ||
                            !account.equals(prefs.getString("watchOwner", null))) return;
                    if (!local.equals(data.watchlist())) {
                        prefs.edit().putString("watchBase", items.toString()).apply();
                        watchlistDirty = true;
                        return;
                    }
                    prefs.edit().putString("watchBase", remote.toString())
                            .putString(MarketData.WATCHLIST_KEY, new JSONArray(next).toString()).apply();
                    if (!local.equals(next)) applyBenefitAccess();
                });
            } catch (java.io.IOException | JSONException ignored) {
                // Keep edits offline. The next successful account refresh retries the merge.
            } finally {
                handler.post(() -> {
                    syncingWatchlist = false;
                    if (watchlistDirty && !isDestroyed()) {
                        watchlistDirty = false;
                        syncWatchlist();
                    }
                });
            }
        });
    }

    private void saveSelection() {
        data.saveWatchlist(watchlist);
        syncWatchlist();
        watchlist = data.watchlist();
        WatchWidget.renderAll(this);
        redraw();
        refreshQuotes();
    }

    void applyBenefitAccess() {
        List<String> updated = data.watchlist();
        if (!watchlist.equals(updated)) {
            watchlist = updated;
            clearUndo();
        }
        WatchWidget.renderAll(this);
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
        // The quote/catalog spinner belongs to the data request, independent of app updates.
        AndroidUpdates.refresh(this, null);
        if (screen == Screen.MARKET) {
            marketRefreshRequested = true;
            refreshingStocks = stockMarket();
            if (refreshingStocks) {
                loadStocks();
                loadStockPage(1, true);
                return;
            }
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
                boolean manual = marketRefreshRequested && !refreshingStocks;
                if (manual) marketRefreshRequested = false;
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
        online = MarketData.isOnline(this);
        if (!online) {
            reconnectingQuotes.addAll(request);
            if (screen == Screen.WATCHLIST) updateBreadth();
            refreshQuoteViews();
        }
        quoteWorker.execute(() -> {
            Set<String> completed = data.refreshQuotes(request);
            WatchWidget.renderAll(this);
            handler.post(() -> {
                if (isDestroyed()) return;
                busyQuotes = false;
                watchRefreshRunning = false;
                reconnectingQuotes.retainAll(watchlist);
                for (String id : request) {
                    if (completed.contains(id)) reconnectingQuotes.remove(id);
                    else reconnectingQuotes.add(id);
                }
                if (screen == Screen.WATCHLIST) {
                    updateBreadth();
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
