package com.cooper.nosceisland;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class WatchWidget extends AppWidgetProvider {
    static final String PIN_CONFIRMED = "com.cooper.nosceisland.WIDGET_ADDED";
    private static final int PRICE = 0xff78eac9;
    private static final int MUTED = 0xffabc9cf;

    private enum Size {
        SMALL(1), MEDIUM(3), LARGE(BenefitClient.DISPLAY_LIMIT);

        final int limit;
        Size(int limit) { this.limit = limit; }

        static Size from(float width, float height) {
            if (width >= 225 && height >= 218) return LARGE;
            if (width >= 182 && height >= 110) return MEDIUM;
            return SMALL;
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (PIN_CONFIRMED.equals(intent.getAction())) {
            renderAll(context);
            if (widgetIds(context, AppWidgetManager.getInstance(context)).length > 0) {
                WidgetQuoteJob.schedule(context);
                Toast.makeText(context, IslandLanguage.text(context, "桌面小组件已添加"), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        super.onReceive(context, intent);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        renderAll(context);
        if (ids.length > 0) WidgetQuoteJob.schedule(context);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        manager.updateAppWidget(id, new Snapshot(context).views(options));
        WidgetQuoteJob.schedule(context);
    }

    static void renderAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] widgetIds = widgetIds(context, manager);
        if (widgetIds.length == 0) return;
        Snapshot snapshot = new Snapshot(context);
        for (int id : widgetIds) {
            manager.updateAppWidget(id, snapshot.views(manager.getAppWidgetOptions(id)));
        }
    }

    static int quoteLimit(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int limit = 0;
        boolean premium = BenefitClient.hasPremiumAccess(context);
        for (int id : widgetIds(context, manager)) {
            if (!premium) return 1;
            Bundle options = manager.getAppWidgetOptions(id);
            for (SizeF size : reportedSizes(options)) limit = Math.max(limit, Size.from(size.getWidth(), size.getHeight()).limit);
            limit = Math.max(limit, Math.max(fallbackSize(options, false).limit, fallbackSize(options, true).limit));
        }
        return limit;
    }

    private static int[] widgetIds(Context context, AppWidgetManager manager) {
        return manager.getAppWidgetIds(new ComponentName(context, WatchWidget.class));
    }

    @SuppressWarnings("deprecation")
    private static List<SizeF> reportedSizes(Bundle options) {
        if (Build.VERSION.SDK_INT < 31) return Collections.emptyList();
        List<SizeF> sizes = Build.VERSION.SDK_INT >= 33
                ? options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF.class)
                : options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
        return sizes == null ? Collections.emptyList() : sizes;
    }

    private static Size fallbackSize(Bundle options, boolean landscape) {
        int width = options.getInt(landscape ? AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
                : AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
        int height = options.getInt(landscape ? AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                : AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        if (width <= 0) width = options.getInt(landscape ? AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
                : AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH);
        if (height <= 0) height = options.getInt(landscape ? AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
                : AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
        return Size.from(width, height);
    }

    private static final class Snapshot {
        private final Context context;
        private final List<String> ids;
        private final Map<String, MarketData.Quote> quotes;
        private final boolean premium;
        private final Map<Size, RemoteViews> layouts = new LinkedHashMap<>();

        Snapshot(Context context) {
            this.context = context;
            MarketData data = new MarketData(context);
            premium = BenefitClient.hasPremiumAccess(context);
            List<String> selected = data.watchlist();
            ids = selected.subList(0, Math.min(selected.size(), premium ? BenefitClient.DISPLAY_LIMIT : 1));
            quotes = data.cachedQuotes(ids);
        }

        RemoteViews views(Bundle options) {
            List<SizeF> sizes = reportedSizes(options);
            if (Build.VERSION.SDK_INT >= 31 && !sizes.isEmpty() && sizes.size() <= 16) {
                Map<SizeF, RemoteViews> alternatives = new LinkedHashMap<>();
                for (SizeF size : sizes) {
                    alternatives.put(size, layout(Size.from(size.getWidth(), size.getHeight())));
                }
                return new RemoteViews(alternatives);
            }
            Size portrait = fallbackSize(options, false);
            Size landscape = fallbackSize(options, true);
            return landscape == portrait ? layout(portrait) : new RemoteViews(layout(landscape), layout(portrait));
        }

        private RemoteViews layout(Size size) {
            return layouts.computeIfAbsent(size, this::buildLayout);
        }

        private RemoteViews buildLayout(Size size) {
            if (size == Size.SMALL || ids.size() <= 1) return single(size);
            RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.watch_widget_list);
            List<String> visible = ids.subList(0, Math.min(size.limit, ids.size()));
            view.removeAllViews(R.id.widget_rows);
            for (String id : visible) {
                RemoteViews row = new RemoteViews(context.getPackageName(), R.layout.watch_widget_row);
                bindQuote(row, id, true);
                row.setOnClickPendingIntent(R.id.widget_row, open(id));
                view.addView(R.id.widget_rows, row);
            }
            if (size == Size.LARGE) {
                MarketData.Quote oldest = null;
                for (String id : visible) {
                    MarketData.Quote quote = quotes.get(id);
                    if (quote == null) {
                        oldest = null;
                        break;
                    }
                    if (oldest == null || quote.receivedAt < oldest.receivedAt) oldest = quote;
                }
                view.setTextViewText(R.id.widget_status, status(oldest));
                view.setViewVisibility(R.id.widget_status, View.VISIBLE);
            }
            return view;
        }

        private RemoteViews single(Size size) {
            String id = ids.isEmpty() ? null : ids.get(0);
            MarketData.Quote quote = quotes.get(id);
            boolean detailed = size != Size.SMALL;
            RemoteViews view = new RemoteViews(context.getPackageName(),
                    detailed ? R.layout.watch_widget_detail : R.layout.watch_widget);
            bindQuote(view, id, detailed);
            if (detailed) {
                String source = id == null ? "" : quote != null && YahooEquities.publicSource(quote.stockSource)
                        ? quote.stockSource : size == Size.LARGE
                        ? new MarketData.Asset(id).label(context) : MarketData.source(id);
                view.setTextViewText(R.id.widget_source, source);
                view.setViewVisibility(R.id.widget_source, id == null ? View.GONE : View.VISIBLE);
            }
            view.setTextViewText(R.id.widget_status,
                    id == null ? IslandLanguage.text(context, "点按添加资产") : quote == null && StockFeed.isStock(id) ? IslandLanguage.text(context, "暂无报价") : status(quote));
            view.setOnClickPendingIntent(R.id.widget_root, open(id));
            return view;
        }

        private String status(MarketData.Quote quote) {
            if (quote != null && !quote.stale() && !quote.stockNote(context).isEmpty())
                return quote.stockNote(context) + " · " + quote.timeLabel();
            return quote == null ? IslandLanguage.text(context, "等待行情")
                    : IslandLanguage.text(context, quote.stale() ? "数据暂未更新 · " : "快照 · ") + quote.timeLabel();
        }

        private void bindQuote(RemoteViews view, String id, boolean showChange) {
            MarketData.Quote quote = quotes.get(id);
            view.setTextViewText(R.id.widget_symbol, id == null ? IslandLanguage.text(context, "暂无自选")
                    : new MarketData.Asset(id).symbol);
            view.setTextViewText(R.id.widget_price, quote == null ? "—" : quote.priceLabel(id));
            int color = quote != null && quote.stale() ? MUTED : DisplayOptions.quoteColor(context, quote, true, PRICE);
            view.setTextColor(R.id.widget_price, color);
            if (showChange) {
                view.setTextViewText(R.id.widget_change, quote == null ? "—" :
                        StockFeed.isStock(id) ? quote.stockChange(context) : quote.changeLabel());
                view.setTextColor(R.id.widget_change, color);
                view.setViewVisibility(R.id.widget_change, id == null ? View.GONE : View.VISIBLE);
            }
        }

        private PendingIntent open(String id) {
            Intent route = id == null ? MainActivity.marketIntent(context) : TrendActivity.intent(context, id)
                    .setData(Uri.fromParts("nosceisland-widget", id, null));
            return PendingIntent.getActivity(context, 0, route, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        }
    }
}
