package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class SettingsActivity extends Activity {
    static final String ASK_OVERLAY = "ask_overlay";
    private SharedPreferences options;
    private ScrollView settingsScroll;
    private int systemTop;
    private int systemBottom;
    private Switch floatingSwitch;
    private boolean updatingSwitch;
    private boolean waitingForOverlayPermission;
    private IslandUi ui;

    @Override protected void onCreate(Bundle state) {
        ui = new IslandUi(this);
        setTheme(ui.dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        options = DisplayOptions.settings(this);
        if (state != null) waitingForOverlayPermission = state.getBoolean("waiting_overlay");

        settingsScroll = new ScrollView(this);
        settingsScroll.setBackgroundColor(ui.paper);
        settingsScroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(dp(20), dp(12), dp(20), dp(20));
        if (Build.VERSION.SDK_INT >= 30) {
            settingsScroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                systemTop = bars.top;
                systemBottom = bars.bottom;
                body.setPadding(dp(20) + bars.left, dp(12), dp(20) + bars.right, dp(20));
                applyOverlaySpace();
                return insets;
            });
        }
        settingsScroll.addView(body);
        setContentView(settingsScroll);

        TextView back = ui.button("‹  返回自选", 14, this::finish);
        back.setContentDescription("返回自选");
        body.addView(back, new LinearLayout.LayoutParams(-2, -2));

        TextView heading = ui.text("设置", 34, ui.ink, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        ui.add(body, heading, 8);

        LinearLayout floating = group(body, "悬浮卡片");
        floatingSwitch = addSwitch(floating, "显示悬浮卡片", FloatingCardService.isRunning());
        floatingSwitch.setOnCheckedChangeListener((button, visible) -> {
            if (updatingSwitch) return;
            if (visible) enableOverlay();
            else {
                FloatingCardService.disable(this);
                applyOverlaySpace();
            }
        });
        DisplayOptions.OverlayStyle overlayStyle = DisplayOptions.overlayStyle(this);
        divider(floating);
        TextView styleValue = ui.text(styleLabel(overlayStyle), 13, ui.secondary, false);
        Switch lock = new Switch(this);
        addAction(floating, "悬浮样式", styleValue, () -> chooseOverlayStyle(styleValue, lock));
        divider(floating);
        configureSwitch(floating, lock, "固定位置", options.getBoolean(DisplayOptions.LOCKED, false));
        lock.setEnabled(canLockOverlay());
        lock.setOnCheckedChangeListener((button, locked) ->
                options.edit().putBoolean(DisplayOptions.LOCKED, locked).apply());
        divider(floating);
        LinearLayout sliderHeader = ui.row();
        TextView opacityLabel = ui.text("不透明度", 15, ui.ink, false);
        sliderHeader.addView(opacityLabel, new LinearLayout.LayoutParams(0, -2, 1));
        TextView opacityValue = ui.text(DisplayOptions.opacity(this) + "%", 13, ui.secondary, true);
        sliderHeader.addView(opacityValue);
        ui.add(floating, sliderHeader, 12);
        SeekBar opacity = new SeekBar(this);
        opacity.setPadding(0, 0, 0, 0);
        opacity.setMinimumHeight(dp(44));
        opacity.setMax(60);
        opacity.setProgress(DisplayOptions.opacity(this) - 40);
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
            WatchWidget.renderAll(this);
        });

        LinearLayout tools = group(body, "桌面与更新");
        addAction(tools, "添加桌面小组件", null, () -> WidgetSetup.show(this));
        divider(tools);
        addAction(tools, "检查更新", ui.text(AndroidUpdates.versionName(this), 12, ui.secondary, false),
                () -> AndroidUpdates.check(this, true));
    }

    @Override protected void onResume() {
        super.onResume();
        FloatingCardService.appVisible(true, this::reflectOverlay);
        if (waitingForOverlayPermission) {
            waitingForOverlayPermission = false;
            if (Settings.canDrawOverlays(this)) {
                startCard();
                return;
            }
            toast("未允许悬浮显示");
        }
        FloatingCardService.restoreFromActivity(this);
        reflectOverlay();
        if (getIntent().getBooleanExtra(ASK_OVERLAY, false)) {
            getIntent().removeExtra(ASK_OVERLAY);
            enableOverlay();
        }
    }

    @Override protected void onPause() {
        FloatingCardService.appVisible(false, null);
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) AndroidUpdates.focus(this, false);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        AndroidUpdates.activityResult(this, requestCode);
    }

    @Override protected void onDestroy() {
        AndroidUpdates.destroyed(this);
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("waiting_overlay", waitingForOverlayPermission);
        super.onSaveInstanceState(state);
    }

    private void enableOverlay() {
        if (Settings.canDrawOverlays(this)) {
            startCard();
            return;
        }
        setOverlayChecked(false);
        new AlertDialog.Builder(this).setTitle("允许显示悬浮卡片")
                .setMessage("在系统设置中选择 Nosce Island，允许在其他应用上层显示，然后返回。")
                .setNegativeButton("取消", null)
                .setPositiveButton("打开系统设置", (dialog, button) -> {
                    waitingForOverlayPermission = true;
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException error) {
                        waitingForOverlayPermission = false;
                        toast("请在系统设置中为 Nosce Island 开启悬浮窗权限");
                    }
                }).show();
    }

    private void startCard() {
        DisplayOptions.setOverlayEnabled(this, true);
        if (FloatingCardService.startFromActivity(this)) {
            setOverlayChecked(true);
        } else {
            DisplayOptions.setOverlayEnabled(this, false);
            setOverlayChecked(false);
            toast("无法开启悬浮卡片，请检查悬浮窗权限");
        }
    }

    private void reflectOverlay() {
        setOverlayChecked(DisplayOptions.overlayEnabled(this) && Settings.canDrawOverlays(this));
    }
    private void setOverlayChecked(boolean value) {
        updatingSwitch = true;
        floatingSwitch.setChecked(value);
        updatingSwitch = false;
        applyOverlaySpace();
    }

    private void applyOverlaySpace() {
        int top = dp(FloatingCardService.appTopClearance());
        int side = dp(FloatingCardService.appSideClearance());
        settingsScroll.setPadding(0, systemTop + top, side, systemBottom);
    }

    private void chooseOverlayStyle(TextView styleValue, Switch lock) {
        DisplayOptions.OverlayStyle[] styles = DisplayOptions.OverlayStyle.values();
        String[] labels = {styleLabel(styles[0]), styleLabel(styles[1])};
        new AlertDialog.Builder(this).setTitle("悬浮样式")
                .setSingleChoiceItems(labels, DisplayOptions.overlayStyle(this).ordinal(), (dialog, index) -> {
                    DisplayOptions.OverlayStyle selected = styles[index];
                    options.edit().putString(DisplayOptions.OVERLAY_STYLE, selected.name()).apply();
                    styleValue.setText(styleLabel(selected));
                    lock.setEnabled(canLockOverlay());
                    applyOverlaySpace();
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private String styleLabel(DisplayOptions.OverlayStyle style) {
        return style == DisplayOptions.OverlayStyle.CAPSULE ? "顶部胶囊（单资产）" : style.label;
    }

    private boolean canLockOverlay() {
        int count = new MarketData(this).watchlist().size();
        return DisplayOptions.overlayStyle(this, count) == DisplayOptions.OverlayStyle.RAIL;
    }

    private String modeLabel() {
        String value = DisplayOptions.appearance(this);
        return "light".equals(value) ? "浅色" : "dark".equals(value) ? "深色" : "跟随系统";
    }

    private void chooseAppearance() {
        String[] choices = {"跟随系统", "浅色", "深色"};
        String[] values = {"system", "light", "dark"};
        String current = DisplayOptions.appearance(this);
        int checked = "light".equals(current) ? 1 : "dark".equals(current) ? 2 : 0;
        new AlertDialog.Builder(this).setTitle("外观")
                .setSingleChoiceItems(choices, checked, (dialog, index) -> {
                    options.edit().putString(DisplayOptions.APPEARANCE, values[index]).apply();
                    dialog.dismiss();
                    recreate();
                }).setNegativeButton("取消", null).show();
    }

    private Switch addSwitch(LinearLayout parent, String title, boolean value) {
        Switch control = new Switch(this);
        configureSwitch(parent, control, title, value);
        return control;
    }

    private void configureSwitch(LinearLayout parent, Switch control, String title, boolean value) {
        control.setText(title);
        control.setTextSize(15);
        control.setTextColor(ui.ink);
        control.setMinHeight(dp(49));
        control.setChecked(value);
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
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
        View divider = new View(this);
        divider.setBackgroundColor(ui.border);
        group.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private int dp(int value) { return ui.dp(value); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
