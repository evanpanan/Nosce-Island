package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public final class SettingsActivity extends Activity {
    private SharedPreferences options;
    private ScrollView settingsScroll;
    private int systemTop;
    private int systemBottom;
    private Switch floatingSwitch;
    private boolean updatingSwitch;
    private boolean waitingForOverlayPermission;
    private int ink;
    private int muted;

    @Override protected void onCreate(Bundle state) {
        boolean dark = DisplayOptions.dark(this);
        setTheme(dark ? R.style.IslandDarkTheme : R.style.IslandTheme);
        super.onCreate(state);
        options = DisplayOptions.settings(this);
        ink = dark ? 0xffeef7f1 : 0xff18352d;
        muted = dark ? 0xffbbd0c4 : 0xff586e64;
        if (state != null) waitingForOverlayPermission = state.getBoolean("waiting_overlay");

        settingsScroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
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

        TextView heading = label("设置", 25, ink);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        body.addView(heading);
        addButton(body, "返回自选", this::finish);

        section(body, "悬浮卡片");
        floatingSwitch = addSwitch(body, "显示悬浮卡片", FloatingCardService.isRunning());
        floatingSwitch.setOnCheckedChangeListener((button, visible) -> {
            if (updatingSwitch) return;
            if (visible) enableOverlay();
            else {
                FloatingCardService.disable(this);
                applyOverlaySpace();
            }
        });
        DisplayOptions.OverlayStyle overlayStyle = DisplayOptions.overlayStyle(this);
        Button styleButton = new Button(this);
        styleButton.setAllCaps(false);
        body.addView(styleButton, new LinearLayout.LayoutParams(-1, -2));
        body.addView(label("默认显示首位自选，添加资产时自动切换。", 13, muted));

        Switch lock = addSwitch(body, "固定位置", options.getBoolean(DisplayOptions.LOCKED, false));
        lock.setOnCheckedChangeListener((button, locked) ->
                options.edit().putBoolean(DisplayOptions.LOCKED, locked).apply());
        styleButton.setText("悬浮样式  ·  " + overlayStyle.label);
        lock.setEnabled(overlayStyle == DisplayOptions.OverlayStyle.RAIL);
        styleButton.setOnClickListener(view -> chooseOverlayStyle(styleButton, lock));
        TextView opacityLabel = label("不透明度  " + DisplayOptions.opacity(this) + "%", 14, ink);
        body.addView(opacityLabel);
        SeekBar opacity = new SeekBar(this);
        opacity.setMax(60);
        opacity.setProgress(DisplayOptions.opacity(this) - 40);
        opacity.setContentDescription("悬浮卡片不透明度");
        opacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int amount, boolean fromUser) {
                int percent = amount + 40;
                opacityLabel.setText("不透明度  " + percent + "%");
                if (fromUser) options.edit().putInt(DisplayOptions.OPACITY, percent).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        body.addView(opacity);

        section(body, "行情外观");
        addButton(body, "外观  ·  " + modeLabel(), this::chooseAppearance);
        Switch red = addSwitch(body, "红涨绿跌", options.getBoolean(DisplayOptions.RED_UP, false));
        red.setOnCheckedChangeListener((button, value) -> {
            options.edit().putBoolean(DisplayOptions.RED_UP, value).apply();
            WatchWidget.renderAll(this);
        });

        section(body, "桌面小组件");
        addButton(body, "添加桌面小组件", () -> WidgetSetup.show(this));
        section(body, "软件更新");
        body.addView(label("当前版本  " + AndroidUpdates.versionName(this), 13, muted));
        addButton(body, "检查更新", () -> AndroidUpdates.check(this, true));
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
        int reserved = floatingSwitch != null && floatingSwitch.isChecked()
                ? dp(FloatingCardService.appClearance(DisplayOptions.overlayStyle(this))) : 0;
        settingsScroll.setPadding(0, systemTop + reserved, 0, systemBottom);
    }

    private void chooseOverlayStyle(Button button, Switch lock) {
        DisplayOptions.OverlayStyle[] styles = DisplayOptions.OverlayStyle.values();
        String[] labels = {styles[0].label, styles[1].label};
        new AlertDialog.Builder(this).setTitle("悬浮样式")
                .setSingleChoiceItems(labels, DisplayOptions.overlayStyle(this).ordinal(), (dialog, index) -> {
                    DisplayOptions.OverlayStyle selected = styles[index];
                    options.edit().putString(DisplayOptions.OVERLAY_STYLE, selected.name()).apply();
                    button.setText("悬浮样式  ·  " + selected.label);
                    lock.setEnabled(selected == DisplayOptions.OverlayStyle.RAIL);
                    applyOverlaySpace();
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private String modeLabel() {
        String value = options.getString(DisplayOptions.APPEARANCE, "system");
        return "light".equals(value) ? "浅色" : "dark".equals(value) ? "深色" : "跟随系统";
    }

    private void chooseAppearance() {
        String[] choices = {"跟随系统", "浅色", "深色"};
        String[] values = {"system", "light", "dark"};
        String current = options.getString(DisplayOptions.APPEARANCE, "system");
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
        control.setText(title);
        control.setTextColor(ink);
        control.setMinHeight(dp(48));
        control.setChecked(value);
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private void addButton(LinearLayout parent, String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }

    private void section(LinearLayout parent, String title) {
        TextView label = label(title, 16, ink);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(18);
        parent.addView(label, params);
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
