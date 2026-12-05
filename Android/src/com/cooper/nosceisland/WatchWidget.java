package com.cooper.nosceisland;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WatchWidget extends AppWidgetProvider {
    static final String PIN_CONFIRMED = "com.cooper.nosceisland.WIDGET_ADDED";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    @Override public void onReceive(Context context, Intent intent) {
        if (PIN_CONFIRMED.equals(intent.getAction())) {
            renderAll(context);
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            if (manager.getAppWidgetIds(new ComponentName(context, WatchWidget.class)).length > 0) {
                Toast.makeText(context, IslandLanguage.text(context, "桌面小组件已添加"), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        super.onReceive(context, intent);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        Context app = context.getApplicationContext();
        renderAll(app);
        PendingResult result = goAsync();
        WORKER.execute(() -> {
            try {
                new MarketData(app).refreshWidgetQuote();
                renderAll(app);
            } finally {
                result.finish();
            }
        });
    }

    static void renderAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName component = new ComponentName(context, WatchWidget.class);
        int[] widgetIds = manager.getAppWidgetIds(component);
        if (widgetIds.length == 0) return;

        MarketData data = new MarketData(context);
        List<String> ids = data.watchlist();
        String id = ids.isEmpty() ? null : ids.get(0);
        MarketData.Quote quote = id == null ? null : data.cachedQuotes(Collections.singleton(id)).get(id);
        RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.watch_widget);
        view.setTextViewText(R.id.widget_symbol, id == null ? IslandLanguage.text(context, "暂无自选") : id);
        view.setTextViewText(R.id.widget_price, quote == null ? "—" : quote.priceLabel(id));
        view.setTextViewText(R.id.widget_status, id == null ? IslandLanguage.text(context, "点按添加资产") : quote == null ? IslandLanguage.text(context, "等待行情")
                : (quote.stale() ? IslandLanguage.text(context, "数据暂未更新 · ") : IslandLanguage.text(context, "快照 · ")) + quote.timeLabel());
        view.setTextColor(R.id.widget_price, DisplayOptions.quoteColor(context, quote, true, 0xffade2c8));
        view.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0,
                id == null ? MainActivity.marketIntent(context) : TrendActivity.intent(context, id), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.updateAppWidget(widgetIds, view);
    }
}
