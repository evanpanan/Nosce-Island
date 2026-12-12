package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.widget.Toast;

final class WidgetSetup {
    private static final String MANUAL =
            "长按桌面空白处，打开「小组件」或「桌面小部件」。如果有「全部」或「安卓小部件」，请在里面查找 Nosce Island。";

    private WidgetSetup() { }

    static void show(Activity activity) {
        AppWidgetManager manager = activity.getSystemService(AppWidgetManager.class);
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle(IslandLanguage.text(activity, "添加桌面小组件"))
                .setMessage(IslandLanguage.text(activity, MANUAL))
                .setNegativeButton(IslandLanguage.text(activity, "关闭"), null)
                .setNeutralButton(IslandLanguage.text(activity, "去桌面"), (window, button) -> openHome(activity));
        if (manager != null && manager.isRequestPinAppWidgetSupported()) {
            dialog.setMessage(IslandLanguage.text(activity, "可以通过系统弹窗添加。若桌面没有弹窗，请手动添加。\n\n") + IslandLanguage.text(activity, MANUAL))
                    .setPositiveButton(IslandLanguage.text(activity, "尝试系统添加"), null);
            AlertDialog panel = dialog.create();
            panel.setOnShowListener(window -> panel.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> request(activity, manager, panel)));
            panel.show();
        } else {
            dialog.show();
        }
    }

    private static void request(Activity activity, AppWidgetManager manager, AlertDialog panel) {
        Intent confirmed = new Intent(activity, WatchWidget.class).setAction(WatchWidget.PIN_CONFIRMED);
        PendingIntent callback = PendingIntent.getBroadcast(activity, 0, confirmed,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        boolean requested;
        try {
            requested = manager.requestPinAppWidget(new ComponentName(activity, WatchWidget.class), null, callback);
        } catch (IllegalStateException | SecurityException ignored) {
            requested = false;
        }
        panel.setMessage((requested ? IslandLanguage.text(activity, "已请求系统弹窗。没有弹窗时请从桌面添加。") : IslandLanguage.text(activity, "当前桌面无法直接添加。"))
                + "\n\n" + IslandLanguage.text(activity, MANUAL));
    }

    private static void openHome(Activity activity) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(activity, IslandLanguage.text(activity, MANUAL), Toast.LENGTH_LONG).show();
        }
    }
}
