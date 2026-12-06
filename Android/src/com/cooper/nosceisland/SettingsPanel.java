package com.cooper.nosceisland;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

final class SettingsPanel extends ScrollView {
    private final MainActivity activity;
    private final SharedPreferences options;
    private final IslandUi ui;
    private final Switch floatingSwitch;
    private boolean updatingSwitch;
    private boolean waitingForOverlayPermission;
    private boolean overlayPermissionDialog;
    private boolean overlayActionFailed;
    private final Runnable onOverlayStyleChanged;

    SettingsPanel(MainActivity activity, IslandUi ui, Bundle state) {
        super(activity);
        this.activity = activity;
        this.ui = ui;
        options = DisplayOptions.settings(activity);
        if (state != null) waitingForOverlayPermission = state.getBoolean("waiting_overlay");

        setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(0, 0, 0, dp(12));
        addView(body);

        LinearLayout floating = group(body, IslandLanguage.text(activity, "悬浮卡片"));
        floatingSwitch = addSwitch(floating, IslandLanguage.text(activity, "显示悬浮卡片"), DisplayOptions.overlayEnabled(activity) && Settings.canDrawOverlays(activity));
        floatingSwitch.setOnCheckedChangeListener((button, visible) -> {
            if (updatingSwitch) return;
            if (visible) enableOverlay();
            else FloatingCardService.disable(activity);
        });
        DisplayOptions.OverlayStyle overlayStyle = DisplayOptions.overlayStyle(activity);
        divider(floating);
        TextView styleValue = ui.text(IslandLanguage.text(activity, overlayStyle.label), 13, ui.secondary, false);
        addAction(floating, IslandLanguage.text(activity, "悬浮样式"), styleValue, () -> chooseOverlayStyle(styleValue));
        divider(floating);
        LinearLayout position = ui.column();
        floating.addView(position);
        Switch lock = addSwitch(position, IslandLanguage.text(activity, "固定位置"), options.getBoolean(DisplayOptions.LOCKED, false));
        lock.setOnCheckedChangeListener((button, locked) ->
                options.edit().putBoolean(DisplayOptions.LOCKED, locked).apply());
        TextView anchored = ui.text(IslandLanguage.text(activity, "灵动岛固定在前置摄像头下方"), 13, ui.secondary, false);
        anchored.setPadding(ui.dp(2), ui.dp(12), ui.dp(2), ui.dp(12));
        position.addView(anchored);
        Runnable reflectPosition = () -> {
            boolean rail = DisplayOptions.overlayStyle(activity) == DisplayOptions.OverlayStyle.RAIL;
            lock.setVisibility(rail ? View.VISIBLE : View.GONE);
            anchored.setVisibility(rail ? View.GONE : View.VISIBLE);
        };
        reflectPosition.run();
        onOverlayStyleChanged = reflectPosition;
        divider(floating);
        LinearLayout sliderHeader = ui.row();
        TextView opacityLabel = ui.text(IslandLanguage.text(activity, "不透明度"), 15, ui.ink, false);
        sliderHeader.addView(opacityLabel, new LinearLayout.LayoutParams(0, -2, 1));
        TextView opacityValue = ui.text(DisplayOptions.opacity(activity) + "%", 13, ui.secondary, true);
        sliderHeader.addView(opacityValue);
        ui.add(floating, sliderHeader, 12);
        SeekBar opacity = new SeekBar(activity);
        opacity.setPadding(0, 0, 0, 0);
        opacity.setMinimumHeight(dp(44));
        opacity.setMax(60);
        opacity.setProgress(DisplayOptions.opacity(activity) - 40);
        opacity.setContentDescription(IslandLanguage.text(activity, "悬浮卡片不透明度"));
        opacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int amount, boolean fromUser) {
                int percent = amount + 40;
                opacityValue.setText(percent + "%");
                if (fromUser) options.edit().putInt(DisplayOptions.OPACITY, percent).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        floating.addView(opacity, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout appearance = group(body, IslandLanguage.text(activity, "行情外观"));
        addAction(appearance, IslandLanguage.text(activity, "外观"), ui.text(modeLabel(), 13, ui.secondary, false), this::chooseAppearance);
        divider(appearance);
        addAction(appearance, IslandLanguage.text(activity, "语言"), ui.text(languageLabel(), 13, ui.secondary, false),
                this::chooseLanguage);
        divider(appearance);
        Switch red = addSwitch(appearance, IslandLanguage.text(activity, "红涨绿跌"), options.getBoolean(DisplayOptions.RED_UP, false));
        red.setOnCheckedChangeListener((button, value) -> {
            options.edit().putBoolean(DisplayOptions.RED_UP, value).apply();
            WatchWidget.renderAll(activity);
        });

        LinearLayout sources = group(body, IslandLanguage.text(activity, "行情数据源"));
        addAction(sources, IslandLanguage.text(activity, "行情数据源"), null, () -> {
            StringBuilder text = new StringBuilder();
            for (String id : new MarketData(activity).watchlist()) {
                if (text.length() > 0) text.append("\n");
                text.append(new MarketData.Asset(id).symbol).append(" · ").append(MarketData.source(id))
                        .append(" · ").append(IslandLanguage.text(activity, "合约标记价"));
            }
            new android.app.AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "行情数据源"))
                    .setMessage(text).setPositiveButton(android.R.string.ok, null).show();
        });

        LinearLayout tools = group(body, IslandLanguage.text(activity, "桌面与更新"));
        addAction(tools, IslandLanguage.text(activity, "添加桌面小组件"), null, () -> WidgetSetup.show(activity));
        divider(tools);
        addAction(tools, IslandLanguage.text(activity, "检查更新"), ui.text(AndroidUpdates.versionName(activity), 12, ui.secondary, false),
                () -> AndroidUpdates.check(activity, true));
        divider(tools);
        addAction(tools, IslandLanguage.text(activity, "意见反馈"), null, () -> new FeedbackDialog(activity, ui).show());
    }

    boolean overlayPermissionPending() {
        return overlayPermissionDialog || waitingForOverlayPermission;
    }

    String overlayControlTitle(boolean running) {
        String label;
        if (running) label = "隐藏悬浮卡片";
        else if (overlayPermissionPending()) label = "等待悬浮窗权限…";
        else if (overlayActionFailed) label = "重试开启悬浮窗";
        else label = "显示悬浮卡片";
        return IslandLanguage.text(activity, label);
    }

    boolean handlePermissionReturn() {
        if (!waitingForOverlayPermission) return false;
        waitingForOverlayPermission = false;
        if (Settings.canDrawOverlays(activity)) {
            startCard();
        } else {
            overlayActionFailed = true;
            activity.refreshOverlayControls();
        }
        return true;
    }

    void saveState(Bundle state) { state.putBoolean("waiting_overlay", waitingForOverlayPermission); }

    void enableOverlay() {
        if (overlayPermissionPending()) return;
        overlayActionFailed = false;
        if (Settings.canDrawOverlays(activity)) {
            startCard();
            return;
        }
        setOverlayChecked(false);
        overlayPermissionDialog = true;
        activity.refreshOverlayControls();
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "允许显示悬浮卡片"))
                .setMessage(IslandLanguage.text(activity, "在系统设置中选择 Nosce Island，允许在其他应用上层显示，然后返回。"))
                .setNegativeButton(IslandLanguage.text(activity, "取消"), null)
                .setPositiveButton(IslandLanguage.text(activity, "打开系统设置"), (window, button) -> {
                    waitingForOverlayPermission = true;
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName())));
                    } catch (ActivityNotFoundException error) {
                        waitingForOverlayPermission = false;
                        overlayActionFailed = true;
                        toast(IslandLanguage.text(activity, "请在系统设置中为 Nosce Island 开启悬浮窗权限"));
                    }
                }).create();
        dialog.setOnDismissListener(ignored -> {
            overlayPermissionDialog = false;
            activity.refreshOverlayControls();
        });
        dialog.show();
    }

    private void startCard() {
        DisplayOptions.setOverlayEnabled(activity, true);
        overlayActionFailed = !FloatingCardService.startFromActivity(activity);
        if (overlayActionFailed) DisplayOptions.setOverlayEnabled(activity, false);
        activity.refreshOverlayControls();
    }

    void reflectOverlay() {
        setOverlayChecked(DisplayOptions.overlayEnabled(activity) && Settings.canDrawOverlays(activity));
    }
    private void setOverlayChecked(boolean value) {
        updatingSwitch = true;
        floatingSwitch.setChecked(value);
        updatingSwitch = false;
    }

    private void chooseOverlayStyle(TextView styleValue) {
        DisplayOptions.OverlayStyle[] styles = DisplayOptions.OverlayStyle.values();
        String[] labels = {IslandLanguage.text(activity, styles[0].label), IslandLanguage.text(activity, styles[1].label)};
        new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "悬浮样式"))
                .setSingleChoiceItems(labels, DisplayOptions.overlayStyle(activity).ordinal(), (dialog, index) -> {
                    DisplayOptions.OverlayStyle selected = styles[index];
                    options.edit().putString(DisplayOptions.OVERLAY_STYLE, selected.name()).apply();
                    styleValue.setText(IslandLanguage.text(activity, selected.label));
                    onOverlayStyleChanged.run();
                    dialog.dismiss();
                }).setNegativeButton(IslandLanguage.text(activity, "取消"), null).show();
    }

    private String languageLabel() {
        String chosen = IslandLanguage.selected(activity);
        for (int i = 0; i < IslandLanguage.CODES.length; i++) {
            if (IslandLanguage.CODES[i].equals(chosen)) return IslandLanguage.NAMES[i];
        }
        return IslandLanguage.text(activity, "跟随系统");
    }

    private void chooseLanguage() {
        String[] names = new String[IslandLanguage.NAMES.length + 1];
        names[0] = IslandLanguage.text(activity, "跟随系统");
        System.arraycopy(IslandLanguage.NAMES, 0, names, 1, IslandLanguage.NAMES.length);
        int checked = 0;
        String current = IslandLanguage.selected(activity);
        for (int i = 0; i < IslandLanguage.CODES.length; i++) {
            if (IslandLanguage.CODES[i].equals(current)) checked = i + 1;
        }
        new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "语言"))
                .setSingleChoiceItems(names, checked, (dialog, index) -> {
                    String selected = index == 0 ? IslandLanguage.SYSTEM : IslandLanguage.CODES[index - 1];
                    dialog.dismiss();
                    if (selected.equals(current)) return;
                    options.edit().putString(IslandLanguage.PREFERENCE, selected).apply();
                    WatchWidget.renderAll(activity);
                    activity.recreate();
                }).setNegativeButton(IslandLanguage.text(activity, "取消"), null).show();
    }

    private String modeLabel() {
        String value = DisplayOptions.appearance(activity);
        return "light".equals(value) ? IslandLanguage.text(activity, "浅色") : "dark".equals(value) ? IslandLanguage.text(activity, "深色") : IslandLanguage.text(activity, "跟随系统");
    }

    private void chooseAppearance() {
        String[] choices = {IslandLanguage.text(activity, "跟随系统"), IslandLanguage.text(activity, "浅色"), IslandLanguage.text(activity, "深色")};
        String[] values = {"system", "light", "dark"};
        String current = DisplayOptions.appearance(activity);
        int checked = "light".equals(current) ? 1 : "dark".equals(current) ? 2 : 0;
        new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "外观"))
                .setSingleChoiceItems(choices, checked, (dialog, index) -> {
                    options.edit().putString(DisplayOptions.APPEARANCE, values[index]).apply();
                    dialog.dismiss();
                    activity.recreate();
                }).setNegativeButton(IslandLanguage.text(activity, "取消"), null).show();
    }

    private Switch addSwitch(LinearLayout parent, String title, boolean value) {
        Switch control = new Switch(activity);
        control.setText(title);
        control.setTextSize(15);
        control.setTextColor(ui.ink);
        control.setMinHeight(dp(49));
        control.setChecked(value);
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private void addAction(LinearLayout parent, String title, TextView value, Runnable action) {
        LinearLayout entry = ui.row();
        entry.setMinimumHeight(dp(49));
        entry.setBackground(ui.interactive(Color.TRANSPARENT, 9, Color.TRANSPARENT));
        entry.setOnClickListener(view -> action.run());
        entry.addView(ui.text(title, 15, ui.ink, false), new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) entry.addView(value);
        TextView arrow = ui.text("›", 21, ui.accent, false);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setPadding(dp(9), 0, 0, 0);
        entry.addView(arrow);
        parent.addView(entry, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout group(LinearLayout body, String title) {
        TextView heading = ui.text(title, 13, ui.secondary, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        ui.add(body, heading, 17);
        LinearLayout group = ui.column();
        group.setPadding(dp(13), dp(1), dp(13), dp(1));
        group.setBackground(ui.background(ui.surface, 17, ui.border));
        ui.add(body, group, 6);
        return group;
    }

    private void divider(LinearLayout group) {
        View divider = new View(activity);
        divider.setBackgroundColor(ui.border);
        group.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private int dp(int value) { return ui.dp(value); }
    private void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }
}
