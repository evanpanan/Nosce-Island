package com.cooper.nosceisland;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import android.util.Base64;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.Chronometer;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

final class SettingsPanel extends ScrollView {
    private enum Section { BENEFITS, OVERLAY, APPEARANCE, TOOLS }
    private final MainActivity activity;
    private final SharedPreferences options;
    private final IslandUi ui;
    private final BenefitClient benefits;
    private final LinearLayout benefitRows;
    private final LinearLayout assetChoices;
    private final TextView updateVersion;
    private boolean benefitBusy;
    private JSONObject benefitStatus;
    private JSONObject pendingLogin;
    private boolean switchingAccount;
    private boolean cancelRequested;
    private String benefitNotice;
    private final Runnable checkBenefitLogin = this::refreshBenefits;
    private final Switch floatingSwitch;
    private boolean updatingSwitch;
    private boolean waitingForOverlayPermission;
    private String requestedAsset;
    private boolean overlayPermissionDialog;
    private boolean overlayActionFailed;
    private final Runnable onOverlayStyleChanged;

    SettingsPanel(MainActivity activity, IslandUi ui, Bundle state) {
        super(activity);
        this.activity = activity;
        this.ui = ui;
        options = DisplayOptions.settings(activity);
        benefits = new BenefitClient(activity);
        if (state != null && state.getBoolean("waiting_overlay")) {
            waitingForOverlayPermission = true;
            requestedAsset = state.getString("requested_asset");
        }

        setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(0, 0, 0, dp(12));
        addView(body);

        benefitRows = group(body, tr("高级权益"), Section.BENEFITS);
        renderBenefits();

        LinearLayout floating = group(body, tr("悬浮卡片"), Section.OVERLAY);
        floatingSwitch = addSwitch(floating, IslandLanguage.text(activity, "显示悬浮卡片"), DisplayOptions.overlayEnabled(activity) && Settings.canDrawOverlays(activity));
        floatingSwitch.setOnCheckedChangeListener((button, visible) -> {
            if (updatingSwitch) return;
            if (visible) enableOverlay();
            else FloatingCardService.disable(activity);
        });
        assetChoices = ui.column();
        floating.addView(assetChoices);
        divider(assetChoices);
        addAction(assetChoices, tr("悬浮资产"), null, this::chooseFloatingAssets);
        updateAssetChoices();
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
        TextView opacityValue = ui.numeric(DisplayOptions.opacity(activity) + "%", 13, ui.accent, true);
        opacityValue.setPadding(dp(8), dp(3), dp(8), dp(3));
        opacityValue.setBackground(ui.chip(ui.accent));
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

        LinearLayout appearance = group(body, tr("行情外观"), Section.APPEARANCE);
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

        LinearLayout tools = group(body, tr("桌面与更新"), Section.TOOLS);
        addAction(tools, tr("美股原生图表"), ui.text(PersonalEquities.enabled(activity)
                ? PersonalEquities.SOURCE : tr("连接"), 12, ui.accent, true), this::editEquities);
        divider(tools);
        addAction(tools, IslandLanguage.text(activity, "添加桌面小组件"), null, () -> WidgetSetup.show(activity));
        divider(tools);
        updateVersion = ui.text("", 12, ui.secondary, false);
        addAction(tools, IslandLanguage.text(activity, "检查更新"), updateVersion,
                () -> AndroidUpdates.check(activity, true));
        reflectAvailableUpdate();
        divider(tools);
        addAction(tools, IslandLanguage.text(activity, "意见反馈"), null, () -> new FeedbackDialog(activity, ui).show());
    }

    private String tr(String source) { return IslandLanguage.text(activity, source); }

    void reflectAvailableUpdate() {
        String available = AndroidUpdates.availableVersion(activity);
        updateVersion.setText(available == null ? AndroidUpdates.versionName(activity) : available);
        updateVersion.setContentDescription(available == null ? null : tr("发现新版本 ") + available);
        GradientDrawable dot = available == null ? null : ui.background(ui.dark ? 0xffff718a : 0xffc63755, 7, Color.TRANSPARENT);
        if (dot != null) dot.setBounds(0, 0, dp(7), dp(7));
        updateVersion.setCompoundDrawablesRelative(dot, null, null, null);
        updateVersion.setCompoundDrawablePadding(dp(6));
    }

    private interface BenefitAction { JSONObject run() throws Exception; }

    private void benefitRequest(BenefitAction action) {
        if (benefitBusy || activity.isDestroyed()) return;
        benefitBusy = true;
        BenefitClient.WORKER.execute(() -> {
            JSONObject result = null;
            Exception error = null;
            try { result = action.run(); }
            catch (Exception failure) { error = failure; }
            JSONObject response = result;
            Exception failure = error;
            activity.runOnUiThread(() -> {
                benefitBusy = false;
                if (activity.isDestroyed()) return;
                if (cancelRequested) {
                    cancelRequested = false;
                    if (benefits.linkDeadline() != 0) {
                        benefitRequest(benefits::cancelLogin);
                        return;
                    }
                }
                boolean redraw = response != null || failure != null || benefitNotice != null || benefitRows.getChildCount() == 0;
                benefitNotice = null;
                if (response != null && response.has("url")) {
                    pendingLogin = response;
                    Uri url = Uri.parse(response.optString("url"));
                    try {
                        if (!"https".equals(url.getScheme()) || !"t.me".equals(url.getHost())) {
                            throw new ActivityNotFoundException();
                        }
                        if (!response.has("qrPng")) activity.startActivity(new Intent(Intent.ACTION_VIEW, url));
                    } catch (ActivityNotFoundException missingTelegram) {
                        benefits.clearLink();
                        benefitNotice = "无法打开 Telegram，请改用扫码登录。";
                    }
                } else if (response != null) {
                    benefitStatus = response;
                    if (response.optBoolean("loginExpired")) benefitNotice = "登录已过期，请重新登录。";
                } else if (failure != null) {
                    benefitNotice = "权益服务暂不可用，请稍后重试。";
                    if (failure instanceof BenefitClient.Failure) {
                        int code = ((BenefitClient.Failure) failure).status;
                        if (code == 403) benefitNotice = "当前账号无法登录。";
                        if (code == 410) benefitNotice = "登录已取消或过期，请重新登录。";
                        if (code == 409) benefitNotice = "已达设备上限，请先在已激活的设备上移除一台。";
                        if (code == 404) benefitNotice = "权益未生效";
                    }
                }
                if (benefits.linkDeadline() == 0 && pendingLogin != null) {
                    pendingLogin = null;
                    switchingAccount = false;
                }
                updateAssetChoices();
                if (redraw) renderBenefits();
                if (response != null && !response.has("url")) activity.applyBenefitAccess();
                removeCallbacks(checkBenefitLogin);
                if (benefits.linkDeadline() > System.currentTimeMillis() && isShown()) {
                    postDelayed(checkBenefitLogin, 3000);
                }
            });
        });
    }

    void refreshBenefits() {
        benefitRequest(() -> {
            long deadline = benefits.linkDeadline();
            if (deadline > System.currentTimeMillis()) {
                try { return benefits.finishLogin(); }
                catch (BenefitClient.Failure error) {
                    if (error.status == 404) return null;
                    if (error.status == 403 || error.status == 409 || error.status == 410) benefits.clearLink();
                    throw error;
                }
            }
            if (deadline != 0) {
                benefits.clearLink();
                return benefits.refresh().put("loginExpired", true);
            }
            return benefits.refresh();
        });
    }

    private void startLogin(boolean qr) {
        if (benefitBusy) return;
        benefitRows.removeAllViews();
        ui.add(benefitRows, ui.text(tr("正在准备登录…"), 14, ui.secondary, false), 10);
        benefitRequest(() -> benefits.startLogin(qr));
    }

    private void showLoginOptions() {
        ui.add(benefitRows, ui.bold(tr("用 Telegram 登录 Nosce"), 16, ui.ink), 8);
        ui.add(benefitRows, ui.text(tr("登录后邀请 1 位好友安装并打开 Island，本机永久免费。Nosce Pro / Plus 登录后，账号永久享有最多 4 台设备的高级权益。"),
                13, ui.secondary, false), 6);
        LinearLayout choices = ui.row();
        TextView local = ui.button(tr("本机登录"), 14, () -> startLogin(false));
        local.setBackground(ui.interactive(0xff52e0b1, 11, Color.TRANSPARENT));
        local.setTextColor(0xff0c292e);
        choices.addView(local, new LinearLayout.LayoutParams(0, -1, 1));
        TextView qr = ui.button(tr("扫码登录"), 14, () -> startLogin(true));
        qr.setBackground(ui.interactive(ui.surface, 11, ui.border));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, -1, 1);
        second.setMarginStart(dp(10));
        choices.addView(qr, second);
        choices.setMinimumHeight(dp(46));
        ui.add(benefitRows, choices, 12);
        if (switchingAccount) addAction(benefitRows, tr("取消"), null, () -> {
            switchingAccount = false;
            renderBenefits();
        });
    }

    private void showConfirmation() {
        boolean qr = pendingLogin != null && pendingLogin.has("qrPng");
        if (qr) {
            Bitmap bitmap = null;
            try {
                byte[] data = Base64.decode(pendingLogin.optString("qrPng"), Base64.DEFAULT);
                bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
            } catch (IllegalArgumentException ignored) { }
            if (bitmap == null) {
                benefitNotice = "权益服务暂不可用，请稍后重试。";
            } else {
                ImageView image = new ImageView(activity);
                image.setImageBitmap(bitmap);
                image.setContentDescription(tr("扫码登录"));
                image.setPadding(dp(4), dp(4), dp(4), dp(4));
                image.setBackground(ui.background(Color.WHITE, 12, Color.TRANSPARENT));
                LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(dp(192), dp(192));
                box.gravity = Gravity.CENTER_HORIZONTAL;
                box.topMargin = dp(10);
                benefitRows.addView(image, box);
            }
        }
        TextView prompt = ui.text(tr(qr ? "用另一台手机扫码，在 Telegram 中核对并确认。" :
                "请在 Telegram 中核对并确认。"), 14, ui.ink, false);
        prompt.setGravity(Gravity.CENTER);
        ui.add(benefitRows, prompt, 10);
        LinearLayout check = ui.row();
        check.setGravity(Gravity.CENTER);
        if (pendingLogin != null) {
            check.addView(ui.text(tr("核对码") + "  ", 13, ui.secondary, false));
            TextView code = ui.bold(pendingLogin.optString("code"), 17, ui.ink);
            code.setTypeface(android.graphics.Typeface.MONOSPACE);
            code.setLetterSpacing(.1f);
            check.addView(code);
        }
        long remaining = benefits.linkDeadline() - System.currentTimeMillis();
        if (Build.VERSION.SDK_INT >= 24 && remaining > 0) {
            Chronometer clock = new Chronometer(activity);
            clock.setCountDown(true);
            clock.setBase(android.os.SystemClock.elapsedRealtime() + remaining);
            clock.setTextColor(ui.secondary);
            clock.setTextSize(13);
            clock.setPadding(dp(14), 0, 0, 0);
            clock.setOnChronometerTickListener(timer -> {
                if (timer.getBase() <= android.os.SystemClock.elapsedRealtime()) {
                    timer.stop();
                    timer.setText("00:00");
                    refreshBenefits();
                }
            });
            check.addView(clock);
            clock.start();
        }
        ui.add(benefitRows, check, 8);
        ui.add(benefitRows, ui.button(tr("取消登录"), 14, () -> {
            if (benefitBusy) cancelRequested = true;
            else benefitRequest(benefits::cancelLogin);
        }), 10);
    }

    private void renderBenefits() {
        benefitRows.removeAllViews();
        boolean pending = benefits.linkDeadline() > System.currentTimeMillis();
        if (pending) showConfirmation();
        if (benefitNotice != null) {
            ui.add(benefitRows, ui.text(tr(benefitNotice), 13, ui.secondary, false), 8);
        }
        JSONObject status = benefitStatus;
        if (pending) return;
        if (!BenefitClient.hasPremiumAccess(activity)) {
            addAction(benefitRows, tr("填写好友邀请码"), null, this::showInvitation);
        }
        if (status == null) {
            if (benefitNotice != null) {
                addAction(benefitRows, tr("重试"), null, this::refreshBenefits);
            } else if (!pending) {
                ui.add(benefitRows, ui.text(tr("正在检查高级权益…"), 13, ui.secondary, false), 8);
            }
            return;
        }
        if (status.optBoolean("nosceAvailable")) {
            JSONArray linked = status.optJSONArray("accounts");
            JSONObject first = linked == null ? null : linked.optJSONObject(0);
            if (first == null || switchingAccount) showLoginOptions();
        } else {
            ui.add(benefitRows, ui.text(tr("Nosce 会员登录尚未开放。"), 13, ui.secondary, false), 8);
        }
        JSONArray accounts = status.optJSONArray("accounts");
        if (accounts == null) return;
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject account = accounts.optJSONObject(i);
            if (account == null) continue;
            JSONArray devices = account.optJSONArray("devices");
            if (devices == null) continue;
            String code = account.isNull("inviteCode") ? "" : account.optString("inviteCode");
            String name = !code.isEmpty() ? tr("本机权益") : account.isNull("planName")
                    ? "Nosce Island" : "Nosce " + account.optString("planName");
            LinearLayout pass = ui.column();
            pass.setPadding(dp(16), dp(15), dp(16), dp(16));
            GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xff0a242b, 0xff144a47});
            gradient.setCornerRadius(dp(15));
            gradient.setStroke(dp(1), 0x55f7d99e);
            pass.setBackground(gradient);
            TextView brand = ui.bold("NOSCE  ·  ISLAND     ✦", 12, 0xfff7d99e);
            brand.setLetterSpacing(.12f);
            ui.add(pass, brand, 0);
            ui.add(pass, ui.bold(name, 26, Color.WHITE), 10);
            if (account.optBoolean("lifetime")) {
                ui.add(pass, ui.text(tr(code.isEmpty() ? "永久有效 · 最多 4 台设备" : "永久有效 · 仅限本机"),
                        13, 0xffd1e6e2, false), 6);
            } else if (!code.isEmpty()) {
                ui.add(pass, ui.text(tr("邀请 1 位好友安装并打开 Island，本机永久解锁。其他设备需分别邀请。"),
                        13, 0xffd1e6e2, false), 8);
                TextView invite = ui.bold(code, 18, Color.WHITE);
                invite.setTextIsSelectable(true);
                ui.add(pass, invite, 10);
                ui.add(pass, ui.button(tr("邀请好友"), 14, () -> {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, "https://island.nosce.xyz/?invite=" + code + "#download");
                    activity.startActivity(Intent.createChooser(send, tr("邀请好友")));
                }), 10);
            } else if (account.optBoolean("active") && account.optLong("validUntil") > 0) {
                String date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                        java.text.DateFormat.SHORT).format(new java.util.Date(account.optLong("validUntil") * 1000L));
                ui.add(pass, ui.text(tr("有效至 ") + date, 13, 0xffd1e6e2, false), 6);
            }
            ui.add(benefitRows, pass, 6);
            LinearLayout heading = ui.row();
            heading.addView(ui.bold(!code.isEmpty() ? tr("已登录") : tr("已激活设备") + "  " + devices.length() + "/" + status.optInt("deviceLimit", 4),
                    14, ui.ink), new LinearLayout.LayoutParams(0, -2, 1));
            if (!switchingAccount) {
                TextView change = ui.button(tr("切换账号"), 13, () -> {
                    switchingAccount = true;
                    renderBenefits();
                });
                change.setTextColor(ui.accent);
                change.setBackground(ui.interactive(Color.TRANSPARENT, 9, Color.TRANSPARENT));
                heading.addView(change);
            }
            ui.add(benefitRows, heading, 10);
            if (!account.optBoolean("active")) {
                addAction(benefitRows, tr("刷新权益"), null, this::refreshBenefits);
            }
            for (int j = 0; j < devices.length(); j++) {
                JSONObject device = devices.optJSONObject(j);
                if (device == null) continue;
                String label = device.optString("label") + (device.optBoolean("current") ? " · " + tr("本机") : "");
                addAction(benefitRows, label, ui.text(tr("移除"), 13, ui.secondary, false),
                        () -> benefitRequest(() -> benefits.remove(account.optString("id"), device.optString("id"))));
            }
        }
    }

    private void updateAssetChoices() {
        assetChoices.setVisibility(BenefitClient.hasPremiumAccess(activity)
                || !new MarketData(activity).hiddenFloating().isEmpty() ? VISIBLE : GONE);
    }

    private void chooseFloatingAssets() {
        MarketData data = new MarketData(activity);
        java.util.Set<String> hidden = data.hiddenFloating();
        java.util.List<String> ids = data.watchlist();
        if (!BenefitClient.hasPremiumAccess(activity)) ids.retainAll(hidden);
        String[] labels = new String[ids.size()];
        boolean[] checked = new boolean[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            labels[i] = new MarketData.Asset(id).symbol + " · " + MarketData.source(id);
            checked[i] = !hidden.contains(id);
        }
        LinearLayout title = ui.column();
        title.setBackgroundColor(ui.surface);
        title.setPadding(dp(22), dp(18), dp(22), dp(12));
        ui.add(title, ui.bold(tr("悬浮资产"), 18, ui.ink), 0);
        ui.add(title, ui.text(tr("按自选顺序显示前 8 个勾选资产。"), 13, ui.secondary, false), 6);
        new AlertDialog.Builder(activity)
                .setCustomTitle(title)
                .setMultiChoiceItems(labels, checked, (dialog, index, visible) -> {
                    if (visible) hidden.remove(ids.get(index));
                    else hidden.add(ids.get(index));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    data.saveHiddenFloating(hidden);
                    updateAssetChoices();
                }).show();
    }

    private void showInvitation() {
        EditText code = new EditText(activity);
        code.setSingleLine(true);
        code.setHint(tr("邀请码"));
        new AlertDialog.Builder(activity)
                .setTitle(tr("填写好友邀请码"))
                .setView(code)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(tr("确认邀请"), (dialog, button) -> {
                    String value = code.getText().toString().trim();
                    activity.registerOpen(value);
                })
                .show();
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

    void saveState(Bundle state) { state.putBoolean("waiting_overlay", waitingForOverlayPermission); state.putString("requested_asset", requestedAsset); }

    void enableOverlay() { enableOverlay(null); }

    void enableOverlay(String asset) {
        if (overlayPermissionPending()) return;
        requestedAsset = asset;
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
        MarketData market = new MarketData(activity);
        java.util.Set<String> before = market.hiddenFloating();
        java.util.List<String> ids = market.watchlist();
        if (requestedAsset != null && ids.contains(requestedAsset)) {
            ids.remove(requestedAsset);
            market.saveHiddenFloating(new java.util.LinkedHashSet<>(ids));
        } else if (!ids.isEmpty() && market.floatingWatchlist().isEmpty()) {
            before = market.hiddenFloating();
            java.util.Set<String> restored = market.hiddenFloating();
            restored.remove(ids.get(0));
            market.saveHiddenFloating(restored);
        }
        requestedAsset = null;
        DisplayOptions.setOverlayEnabled(activity, true);
        overlayActionFailed = !FloatingCardService.startFromActivity(activity);
        if (overlayActionFailed) {
            market.saveHiddenFloating(before);
            DisplayOptions.setOverlayEnabled(activity, false);
        }
        activity.refreshOverlayControls();
    }

    void reflectOverlay() {
        updateAssetChoices();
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
        control.setMinHeight(dp(51));
        control.setSwitchPadding(dp(12));
        control.setChecked(value);
        parent.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private EditText equityField(String hint) {
        EditText field = new EditText(activity);
        field.setHint(hint);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    private void editEquities() {
        boolean connected = PersonalEquities.enabled(activity);
        EditText key = equityField("API Key ID");
        EditText secret = equityField("API Secret");
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(connected ? PersonalEquities.SOURCE : tr("连接个人 Alpaca 账户"))
                .setMessage(tr("仅 IEX 成交。建议使用模拟账户密钥，仅存本机，只请求行情。"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(connected ? tr("断开并删除密钥") : tr("验证并连接"), null);
        if (!connected) {
            LinearLayout form = ui.column();
            form.setPadding(dp(24), dp(8), dp(24), 0);
            form.addView(key);
            form.addView(secret);
            builder.setView(form);
        }
        AlertDialog dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String token = key.getText().toString().trim();
            String password = secret.getText().toString().trim();
            button.setEnabled(false);
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            new Thread(() -> {
                try {
                    if (connected) PersonalEquities.disconnect(activity);
                    else PersonalEquities.connect(activity, token, password);
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed() || activity.isFinishing()) return;
                        dialog.dismiss();
                        activity.recreate();
                    });
                } catch (Exception failure) {
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed() || activity.isFinishing()) return;
                        button.setEnabled(true);
                        dialog.setCancelable(true);
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                        toast(tr(connected ? "无法更新本机钥匙串。" : "无法验证行情，请检查密钥、权限和网络。"));
                    });
                }
            }, "personal-market-data").start();
        });
    }

    private void addAction(LinearLayout parent, String title, TextView value, Runnable action) {
        LinearLayout entry = ui.row();
        entry.setMinimumHeight(dp(51));
        entry.setBackground(ui.interactive(Color.TRANSPARENT, 9, Color.TRANSPARENT));
        entry.setOnClickListener(view -> action.run());
        entry.addView(ui.text(title, 15, ui.ink, false), new LinearLayout.LayoutParams(0, -2, 1));
        if (value != null) {
            value.setMaxWidth(dp(135));
            value.setPadding(dp(5), 0, 0, 0);
            entry.addView(value);
        }
        TextView arrow = ui.text("›", 21, ui.secondary, false);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setPadding(dp(9), 0, 0, 0);
        entry.addView(arrow);
        parent.addView(entry, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout group(LinearLayout body, String title, Section section) {
        LinearLayout header = ui.row();
        header.setPadding(dp(4), 0, 0, 0);
        View icon = sectionIcon(section);
        header.addView(icon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView heading = ui.bold(title, 14, ui.ink);
        heading.setPadding(dp(7), 0, 0, 0);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        header.addView(heading);
        ui.add(body, header, 19);
        LinearLayout group = ui.column();
        group.setPadding(dp(15), dp(3), dp(15), dp(3));
        group.setBackground(ui.background(ui.surface, 16, Color.TRANSPARENT));
        ui.add(body, group, 8);
        return group;
    }

    private View sectionIcon(Section section) {
        return new View(activity) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.scale(getWidth() / 24f, getHeight() / 24f);
                paint.setColor(ui.accent);
                paint.setStrokeWidth(2);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStrokeCap(Paint.Cap.ROUND);
                switch (section) {
                    case BENEFITS:
                        path.reset();
                        path.moveTo(2, 9); path.lineTo(7, 3); path.lineTo(17, 3);
                        path.lineTo(22, 9); path.lineTo(12, 21); path.close();
                        canvas.drawPath(path, paint);
                        canvas.drawLine(2, 9, 22, 9, paint);
                        break;
                    case OVERLAY:
                        canvas.drawRoundRect(2, 4, 22, 20, 3, 3, paint);
                        paint.setStyle(Paint.Style.FILL);
                        canvas.drawRoundRect(11, 11, 19, 17, 1, 1, paint);
                        break;
                    case APPEARANCE:
                        canvas.drawCircle(12, 12, 9, paint);
                        paint.setStyle(Paint.Style.FILL);
                        canvas.drawArc(3, 3, 21, 21, -90, 180, true, paint);
                        break;
                    case TOOLS:
                        for (int x = 3; x <= 14; x += 11) {
                            for (int y = 3; y <= 14; y += 11) {
                                canvas.drawRoundRect(x, y, x + 7, y + 7, 1.5f, 1.5f, paint);
                            }
                        }
                        break;
                }
                canvas.restore();
            }
        };
    }

    private void divider(LinearLayout group) {
        View divider = new View(activity);
        divider.setBackgroundColor(ui.border);
        group.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2)));
    }

    private int dp(int value) { return ui.dp(value); }
    private void toast(String message) { Toast.makeText(activity, message, Toast.LENGTH_SHORT).show(); }
}
