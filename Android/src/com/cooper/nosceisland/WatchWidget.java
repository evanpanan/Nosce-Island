package com.cooper.nosceisland;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.widget.RemoteViews;

import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class WatchWidget extends AppWidgetProvider {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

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
        String id = data.watchlist().get(0);
        MarketData.Quote quote = data.cachedQuotes(Collections.singleton(id)).get(id);
        RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.watch_widget);
        view.setTextViewText(R.id.widget_symbol, id);
        view.setTextViewText(R.id.widget_price, quote == null ? "—" : quote.priceLabel());
        view.setTextViewText(R.id.widget_status, quote == null ? "等待行情"
                : "快照 · " + quote.timeLabel());
        view.setTextColor(R.id.widget_price, quote != null && quote.change != null && quote.change < 0
                ? Color.rgb(244, 170, 169) : Color.rgb(173, 226, 200));
        view.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.updateAppWidget(widgetIds, view);
    }
}
