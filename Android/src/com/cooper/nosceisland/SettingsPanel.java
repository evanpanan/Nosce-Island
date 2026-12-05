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

        LinearLayout floating = group(body, "悬浮卡片");
        floatingSwitch = addSwitch(floating, "显示悬浮卡片", DisplayOptions.overlayEnabled(activity) && Settings.canDrawOverlays(activity));
        floatingSwitch.setOnCheckedChangeListener((button, visible) -> {
            if (updatingSwitch) return;
            if (visible) enableOverlay();
            else FloatingCardService.disable(activity);
        });
        DisplayOptions.OverlayStyle overlayStyle = DisplayOptions.overlayStyle(activity);
        divider(floating);
        TextView styleValue = ui.text(styleLabel(overlayStyle), 13, ui.secondary, false);
        addAction(floating, "悬浮样式", styleValue, () -> chooseOverlayStyle(styleValue));
        divider(floating);
        Switch lock = addSwitch(floating, "固定位置", options.getBoolean(DisplayOptions.LOCKED, false));
        lock.setOnCheckedChangeListener((button, locked) ->
                options.edit().putBoolean(DisplayOptions.LOCKED, locked).apply());
        divider(floating);
        LinearLayout sliderHeader = ui.row();
        TextView opacityLabel = ui.text("不透明度", 15, ui.ink, false);
        sliderHeader.addView(opacityLabel, new LinearLayout.LayoutParams(0, -2, 1));
        TextView opacityValue = ui.text(DisplayOptions.opacity(activity) + "%", 13, ui.secondary, true);
        sliderHeader.addView(opacityValue);
        ui.add(floating, sliderHeader, 12);
        SeekBar opacity = new SeekBar(activity);
        opacity.setPadding(0, 0, 0, 0);
        opacity.setMinimumHeight(dp(44));
        opacity.setMax(60);
        opacity.setProgress(DisplayOptions.opacity(activity) - 40);
        opacity.setContentDescription("悬浮卡片不透明度");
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

        LinearLayout appearance = group(body, "行情外观");
        addAction(appearance, "外观", ui.text(modeLabel(), 13, ui.secondary, false), this::chooseAppearance);
        divider(appearance);
        Switch red = addSwitch(appearance, "红涨绿跌", options.getBoolean(DisplayOptions.RED_UP, false));
        red.setOnCheckedChangeListener((button, value) -> {
            options.edit().putBoolean(DisplayOptions.RED_UP, value).apply();
            WatchWidget.renderAll(activity);
        });

        LinearLayout tools = group(body, "桌面与更新");
        addAction(tools, "添加桌面小组件", null, () -> WidgetSetup.show(activity));
        divider(tools);
        addAction(tools, "检查更新", ui.text(AndroidUpdates.versionName(activity), 12, ui.secondary, false),
                () -> AndroidUpdates.check(activity, true));
    }

    boolean handlePermissionReturn() {
        if (!waitingForOverlayPermission) return false;
        waitingForOverlayPermission = false;
        if (Settings.canDrawOverlays(activity)) {
            startCard();
            return true;
        }
        toast("未允许悬浮显示");
        return false;
    }

    void saveState(Bundle state) { state.putBoolean("waiting_overlay", waitingForOverlayPermission); }

    void enableOverlay() {
        if (Settings.canDrawOverlays(activity)) {
            startCard();
            return;
        }
        setOverlayChecked(false);
        new AlertDialog.Builder(activity).setTitle("允许显示悬浮卡片")
                .setMessage("在系统设置中选择 Nosce Island，允许在其他应用上层显示，然后返回。")
                .setNegativeButton("取消", null)
                .setPositiveButton("打开系统设置", (dialog, button) -> {
                    waitingForOverlayPermission = true;
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName())));
                    } catch (ActivityNotFoundException error) {
                        waitingForOverlayPermission = false;
                        toast("请在系统设置中为 Nosce Island 开启悬浮窗权限");
                    }
                }).show();
    }

    private void startCard() {
        DisplayOptions.setOverlayEnabled(activity, true);
        if (FloatingCardService.startFromActivity(activity)) {
            setOverlayChecked(true);
        } else {
            DisplayOptions.setOverlayEnabled(activity, false);
            setOverlayChecked(false);
            toast("无法开启悬浮卡片，请检查悬浮窗权限");
        }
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
        String[] labels = {styleLabel(styles[0]), styleLabel(styles[1])};
        new AlertDialog.Builder(activity).setTitle("悬浮样式")
                .setSingleChoiceItems(labels, DisplayOptions.overlayStyle(activity).ordinal(), (dialog, index) -> {
                    DisplayOptions.OverlayStyle selected = styles[index];
                    options.edit().putString(DisplayOptions.OVERLAY_STYLE, selected.name()).apply();
                    styleValue.setText(styleLabel(selected));
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private String styleLabel(DisplayOptions.OverlayStyle style) {
        return style == DisplayOptions.OverlayStyle.CAPSULE ? "顶部胶囊（单资产）" : style.label;
    }

    private String modeLabel() {
        String value = DisplayOptions.appearance(activity);
        return "light".equals(value) ? "浅色" : "dark".equals(value) ? "深色" : "跟随系统";
    }

    private void chooseAppearance() {
        String[] choices = {"跟随系统", "浅色", "深色"};
        String[] values = {"system", "light", "dark"};
        String current = DisplayOptions.appearance(activity);
        int checked = "light".equals(current) ? 1 : "dark".equals(current) ? 2 : 0;
        new AlertDialog.Builder(activity).setTitle("外观")
                .setSingleChoiceItems(choices, checked, (dialog, index) -> {
                    options.edit().putString(DisplayOptions.APPEARANCE, values[index]).apply();
                    dialog.dismiss();
                    activity.recreate();
                }).setNegativeButton("取消", null).show();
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
