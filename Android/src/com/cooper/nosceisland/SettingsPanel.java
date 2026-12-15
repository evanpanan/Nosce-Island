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
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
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
    private boolean inviteAfterLogin;
    private boolean cancelRequested;
    private String benefitNotice;
    private final Runnable checkBenefitLogin = this::refreshBenefits;
    private final Switch floatingSwitch;
    private boolean updatingSwitch;
    private boolean waitingForOverlayPermission;
    private String requestedAsset;
    private boolean overlayPermissionDialog;
    private boolean overlayActionFailed;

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
        benefitRows.setPadding(dp(16), dp(16), dp(16), dp(10));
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
        divider(floating);
        Switch style = addSwitch(floating, tr("悬浮样式"),
                DisplayOptions.overlayStyle(activity) == DisplayOptions.OverlayStyle.CAPSULE);
        divider(floating);
        Switch lock = addSwitch(floating, tr("固定位置"), options.getBoolean(DisplayOptions.LOCKED, false));
        lock.setOnCheckedChangeListener((button, locked) ->
                options.edit().putBoolean(DisplayOptions.LOCKED, locked).apply());
        TextView anchored = ui.text(tr("灵动岛固定在前置摄像头下方"), 13, ui.secondary, false);
        anchored.setMinHeight(dp(51));
        anchored.setGravity(Gravity.CENTER_VERTICAL);
        floating.addView(anchored);
        reflectOverlayStyle(style, lock, anchored);
        style.setOnCheckedChangeListener((button, capsule) -> {
            DisplayOptions.OverlayStyle selected = capsule
                    ? DisplayOptions.OverlayStyle.CAPSULE : DisplayOptions.OverlayStyle.RAIL;
            options.edit().putString(DisplayOptions.OVERLAY_STYLE, selected.name()).apply();
            reflectOverlayStyle(style, lock, anchored);
        });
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

        LinearLayout tools = group(body, tr("关于"), Section.TOOLS);
        updateVersion = ui.text("", 12, ui.secondary, false);
        addAction(tools, IslandLanguage.text(activity, "检查更新"), updateVersion,
                () -> AndroidUpdates.check(activity, true));
        reflectAvailableUpdate();
        divider(tools);
        addAction(tools, IslandLanguage.text(activity, "意见反馈"), null, () -> new FeedbackDialog(activity, ui).show());
    }

    private void withIcon(TextView view, int resource, int color) {
        android.graphics.drawable.Drawable icon = activity.getDrawable(resource).mutate();
        icon.setTint(color);
        icon.setBounds(0, 0, dp(18), dp(18));
        view.setCompoundDrawablesRelative(icon, null, null, null);
        view.setCompoundDrawablePadding(dp(8));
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
                if (activity.isDestroyed() || activity.isFinishing()) return;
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
                    benefitNotice = BenefitClient.invitationNotice(response.optString("invitationState"));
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
                if (benefits.linkDeadline() == 0 && (pendingLogin != null || (response != null && response.optBoolean("loginExpired")))) {
                    pendingLogin = null;
                    switchingAccount = false;
                }
                updateAssetChoices();
                if (redraw) renderBenefits();
                if (inviteAfterLogin && benefits.linkDeadline() == 0) {
                    inviteAfterLogin = false;
                    JSONObject account = currentAccount();
                    if (account != null && isShown()) showInviteCard(account);
                }
                if (response != null && !response.has("url")) {
                    JSONObject account = currentAccount();
                    activity.bindWatchlist(account == null ? null : account.optString("id", null));
                    activity.applyBenefitAccess();
                }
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

    private void startLogin(boolean qr) { startLogin(qr, false); }

    private void startLogin(boolean qr, boolean fromInvite) {
        if (benefitBusy) return;
        inviteAfterLogin = fromInvite;
        benefitRows.removeAllViews();
        ui.add(benefitRows, ui.text(tr("正在准备登录…"), 14, ui.secondary, false), 10);
        benefitRequest(() -> benefits.startLogin(qr));
    }

    private void showLoginOptions() {
        ui.add(benefitRows, ui.bold(tr("用 Telegram 登录 Nosce"), 17, ui.ink), 0);
        if (!switchingAccount) {
            benefitHint(R.drawable.benefit_invite, "邀请 1 位新好友用 Telegram 首次登录 Island，本机永久解锁。");
            benefitHint(R.drawable.benefit_devices, "Nosce Pro / Plus 登录后，最多 4 台设备永久可用。");
        }
        LinearLayout choices = ui.row();
        TextView local = ui.button(tr("本机登录"), 14, () -> startLogin(false));
        local.setBackground(ui.interactive(0xff52e0b1, 11, Color.TRANSPARENT));
        local.setTextColor(0xff0c292e);
        withIcon(local, R.drawable.benefit_send, 0xff0c292e);
        choices.addView(local, new LinearLayout.LayoutParams(0, -1, 1));
        TextView qr = ui.button(tr("扫码登录"), 14, () -> startLogin(true));
        qr.setBackground(ui.interactive(ui.surface, 11, ui.border));
        withIcon(qr, R.drawable.benefit_qr, ui.ink);
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, -1, 1);
        second.setMarginStart(dp(10));
        choices.addView(qr, second);
        choices.setMinimumHeight(dp(48));
        ui.add(benefitRows, choices, 12);
        if (switchingAccount) addAction(benefitRows, tr("取消"), null, () -> {
            switchingAccount = false;
            renderBenefits();
        });
    }

    private void benefitHint(int icon, String message) {
        TextView line = ui.text(tr(message), 13, ui.secondary, false);
        line.setLineSpacing(dp(2), 1);
        withIcon(line, icon, ui.accent);
        ui.add(benefitRows, line, 10);
    }

    private JSONObject currentAccount() {
        JSONArray accounts = benefitStatus == null ? null : benefitStatus.optJSONArray("accounts");
        return accounts == null ? null : accounts.optJSONObject(0);
    }

    private void addInviteButton(JSONObject account) {
        TextView button = benefitAction("邀请好友", ui.accent, () -> showInviteCard(account));
        withIcon(button, R.drawable.benefit_invite, ui.accent);
        button.setBackground(ui.interactive(ui.tint, 11, Color.TRANSPARENT));
        button.setPadding(dp(14), 0, dp(14), 0);
        ui.add(benefitRows, button, 12);
    }

    private boolean addQR(LinearLayout parent, JSONObject data, String description) {
        Bitmap bitmap;
        try {
            byte[] bytes = Base64.decode(data.optString("qrPng"), Base64.DEFAULT);
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException ignored) { return false; }
        if (bitmap == null) return false;
        ImageView image = new ImageView(activity);
        image.setImageBitmap(bitmap);
        image.setContentDescription(tr(description));
        image.setPadding(dp(4), dp(4), dp(4), dp(4));
        image.setBackground(ui.background(Color.WHITE, 12, Color.TRANSPARENT));
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(dp(192), dp(192));
        box.gravity = Gravity.CENTER_HORIZONTAL;
        box.topMargin = dp(10);
        parent.addView(image, box);
        return true;
    }

    private void showInviteCard(JSONObject account) {
        LinearLayout body = ui.column();
        body.setPadding(dp(22), dp(14), dp(22), dp(6));
        body.setBackgroundColor(ui.surface);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(tr("邀请好友"))
                .setView(scroll).setNegativeButton(tr("完成"), null).show();
        if (account == null) {
            ui.add(body, ui.text(tr("登录后即可生成专属邀请卡。已在浏览器登录 Nosce？也可以直接打开官网邀请页。"),
                    14, ui.ink, false), 0);
            ui.add(body, ui.button(tr("本机登录"), 14, () -> {
                dialog.dismiss();
                startLogin(false, true);
            }), 14);
            ui.add(body, ui.button(tr("扫码登录"), 14, () -> {
                dialog.dismiss();
                startLogin(true, true);
            }), 8);
        } else {
            LinearLayout content = ui.column();
            ui.add(body, content, 0);
            loadInviteCard(dialog, content, account);
        }
        ui.add(body, benefitAction("打开官网邀请页", ui.accent, () -> {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://island.nosce.xyz/invite")));
            } catch (ActivityNotFoundException missing) { toast(tr("权益服务暂不可用，请稍后重试。")); }
        }), 8);
    }

    private void loadInviteCard(AlertDialog dialog, LinearLayout content, JSONObject account) {
        String id = account.optString("id");
        content.removeAllViews();
        ui.add(content, ui.text(tr("正在检查高级权益…"), 14, ui.secondary, false), 12);
        BenefitClient.WORKER.execute(() -> {
            JSONObject result;
            try { result = benefits.invitationCard(id); }
            catch (java.io.IOException | org.json.JSONException failure) { result = null; }
            JSONObject card = result;
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing() || activity.isDestroyed() || activity.isFinishing()) return;
                JSONObject current = currentAccount();
                if (current == null || !id.equals(current.optString("id"))) {
                    dialog.dismiss();
                    return;
                }
                content.removeAllViews();
                if (card == null) {
                    ui.add(content, ui.text(tr("权益服务暂不可用，请稍后重试。"), 14, ui.secondary, false), 12);
                    ui.add(content, ui.button(tr("重试"), 14, () -> loadInviteCard(dialog, content, account)), 10);
                    return;
                }
                addQR(content, card, "邀请好友");
                String code = card.isNull("code") ? null : card.optString("code");
                String link = BenefitClient.inviteLink(code);
                if (code != null) {
                    TextView token = ui.bold(code, 19, ui.ink);
                    token.setTypeface(android.graphics.Typeface.MONOSPACE);
                    token.setTextIsSelectable(true);
                    token.setGravity(Gravity.CENTER);
                    ui.add(content, token, 10);
                    if (!card.isNull("label")) {
                        String label = code.equals(current.optString("inviteCode")) ? tr("本机") : card.optString("label");
                        TextView target = ui.text(tr("解锁设备") + " · " + label, 14, ui.accent, true);
                        target.setGravity(Gravity.CENTER);
                        ui.add(content, target, 6);
                    }
                }
                TextView hint = ui.text(tr(code == null ? "邀请已确认。可继续分享下载链接。" :
                        "扫码下载 Island，用 Telegram 首次登录后确认邀请。"), 14, ui.secondary, false);
                hint.setGravity(Gravity.CENTER);
                ui.add(content, hint, 12);
                TextView share = ui.button(tr("分享链接"), 15, () -> {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link);
                    activity.startActivity(Intent.createChooser(send, tr("邀请好友")));
                });
                share.setTextColor(0xff0c292e);
                share.setBackground(ui.interactive(0xff52e0b1, 11, Color.TRANSPARENT));
                ui.add(content, share, 14);
                ui.add(content, ui.button(tr("复制链接"), 14, () -> {
                    android.content.ClipboardManager clipboard = activity.getSystemService(android.content.ClipboardManager.class);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(tr("邀请好友"), link));
                    toast(tr("已复制"));
                }), 8);
            });
        });
    }

    private void showConfirmation() {
        boolean qr = pendingLogin != null && pendingLogin.has("qrPng");
        if (qr && !addQR(benefitRows, pendingLogin, "扫码登录")) {
            benefitNotice = "权益服务暂不可用，请稍后重试。";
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
            inviteAfterLogin = false;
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
        JSONArray accounts = status == null ? null : status.optJSONArray("accounts");
        if (status == null) {
            if (benefitNotice != null) {
                addAction(benefitRows, tr("重试"), null, this::refreshBenefits);
            } else {
                ui.add(benefitRows, ui.text(tr("正在检查高级权益…"), 13, ui.secondary, false), 0);
            }
        } else if (switchingAccount || accounts == null || accounts.length() == 0) {
            if (status.optBoolean("nosceAvailable")) showLoginOptions();
            else ui.add(benefitRows, ui.text(tr("Nosce 会员登录尚未开放。"), 13, ui.secondary, false), 0);
        } else {
            for (int i = 0; i < accounts.length(); i++) {
                JSONObject account = accounts.optJSONObject(i);
                if (account != null) showAccount(account);
            }
        }
        if (!switchingAccount && currentAccount() == null) addInviteButton(null);
        if (!switchingAccount && !BenefitClient.hasPremiumAccess(activity)) {
            View separator = new View(activity);
            separator.setBackgroundColor(ui.border);
            LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(-1, 1);
            rule.topMargin = dp(14);
            benefitRows.addView(separator, rule);
            TextView enter = benefitAction("填写好友邀请码", ui.accent, this::showInvitation);
            withIcon(enter, R.drawable.benefit_ticket, ui.accent);
            enter.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            ui.add(benefitRows, enter, 4);
        }
    }

    private TextView benefitAction(String title, int color, Runnable action) {
        TextView button = ui.button(tr(title), 14, action);
        button.setMinHeight(dp(48));
        button.setPadding(0, 0, 0, 0);
        button.setTextColor(color);
        button.setBackground(ui.interactive(Color.TRANSPARENT, 9, Color.TRANSPARENT));
        return button;
    }

    private void showAccount(JSONObject account) {
        JSONArray devices = account.optJSONArray("devices");
        if (devices == null) devices = new JSONArray();
        boolean active = account.optBoolean("active");
        String code = account.isNull("inviteCode") ? "" : account.optString("inviteCode");
        String name = account.isNull("planName") ? "Nosce Island" : "Nosce " + account.optString("planName");
        LinearLayout pass = ui.column();
        pass.setPadding(dp(14), dp(14), dp(14), dp(14));
        pass.setBackground(ui.background(ui.tint, 12, Color.TRANSPARENT));
        TextView title = ui.bold(name, 19, ui.ink);
        withIcon(title, active ? R.drawable.benefit_verified : R.drawable.benefit_invite, ui.accent);
        ui.add(pass, title, 0);
        String summary = tr("已登录");
        if (account.optBoolean("lifetime")) {
            summary = tr(code.isEmpty() ? "永久有效 · 最多 4 台设备" : "永久有效 · 仅限本机");
        } else if (active && account.optLong("validUntil") > 0) {
            summary = tr("有效至 ") + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                    java.text.DateFormat.SHORT).format(new java.util.Date(account.optLong("validUntil") * 1000L));
        }
        TextView subtitle = ui.text(summary, 13, ui.accent, false);
        subtitle.setPadding(dp(26), 0, 0, 0);
        ui.add(pass, subtitle, 4);
        ui.add(benefitRows, pass, 0);
        addInviteButton(account);
        if (!active && !code.isEmpty()) {
            ui.add(benefitRows, ui.text(tr("邀请 1 位新好友用 Telegram 首次登录 Island，本机永久解锁。其他设备需分别邀请。"),
                    14, ui.secondary, false), 14);
            TextView invite = ui.bold(code, 18, ui.ink);
            invite.setTypeface(android.graphics.Typeface.MONOSPACE);
            invite.setTextIsSelectable(true);
            invite.setGravity(Gravity.CENTER);
            ui.add(benefitRows, invite, 12);
            ui.add(benefitRows, benefitAction("刷新权益", ui.accent, this::refreshBenefits), 10);
        }
        JSONObject local = null;
        if (code.isEmpty()) {
            ui.add(benefitRows, ui.bold(tr("已激活设备") + "  " + devices.length() + "/"
                    + benefitStatus.optInt("deviceLimit", 4), 14, ui.ink), 14);
        }
        for (int j = 0; j < devices.length(); j++) {
            JSONObject device = devices.optJSONObject(j);
            if (device == null) continue;
            boolean current = device.optBoolean("current");
            if (current) local = device;
            if (!code.isEmpty()) continue;
            LinearLayout row = ui.row();
            row.setMinimumHeight(dp(44));
            row.addView(ui.text(device.optString("label"), 14, ui.ink, false), new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(current ? ui.text(tr("本机"), 13, ui.secondary, false)
                    : benefitAction("移除", ui.accent, () -> confirmRemoval(account, device)));
            ui.add(benefitRows, row, 0);
        }
        JSONObject current = local;
        LinearLayout session = ui.row();
        TextView change = benefitAction("切换账号", ui.accent, () -> {
            if (benefitBusy) return;
            switchingAccount = true;
            benefitNotice = null;
            renderBenefits();
        });
        change.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        session.addView(change, new LinearLayout.LayoutParams(0, -2, 1));
        int red = ui.dark ? 0xffff718a : 0xffc63755;
        TextView signOut = benefitAction("退出登录", red, () -> {
            if (current != null) confirmRemoval(account, current);
            else refreshBenefits();
        });
        withIcon(signOut, R.drawable.benefit_logout, red);
        signOut.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        signOut.setMaxWidth(getResources().getDisplayMetrics().widthPixels / 2 - dp(32));
        session.addView(signOut, new LinearLayout.LayoutParams(-2, -2));
        divider(benefitRows);
        ui.add(benefitRows, session, 4);
    }

    private void confirmRemoval(JSONObject account, JSONObject device) {
        boolean local = device.optBoolean("current");
        new AlertDialog.Builder(activity)
                .setTitle(local ? tr("退出本机登录？") : tr("移除设备") + " · " + device.optString("label"))
                .setMessage(tr(local ? "仅退出本机的 Nosce 账号，自选和设置会保留，其他设备不受影响。"
                        : "这台设备需要重新登录才能使用高级权益。"))
                .setNegativeButton(tr("取消"), null)
                .setPositiveButton(tr(local ? "退出登录" : "移除"), (dialog, which) -> {
                    if (benefitBusy || benefits.linkDeadline() != 0) {
                        toast(tr("正在检查高级权益…"));
                        return;
                    }
                    String id = account.optString("id");
                    String target = device.optString("id");
                    if (!hasBinding(id, target, local)) {
                        refreshBenefits();
                        return;
                    }
                    benefitRequest(() -> {
                        try { return benefits.remove(id, target); }
                        catch (BenefitClient.Failure error) {
                            if (error.status == 404) return benefits.refresh();
                            throw error;
                        }
                    });
                }).show();
    }

    private boolean hasBinding(String account, String device, boolean local) {
        JSONArray linked = benefitStatus == null ? null : benefitStatus.optJSONArray("accounts");
        if (linked == null || account.isEmpty() || device.isEmpty()) return false;
        for (int i = 0; i < linked.length(); i++) {
            JSONObject item = linked.optJSONObject(i);
            if (item == null || !account.equals(item.optString("id"))) continue;
            JSONArray devices = item.optJSONArray("devices");
            if (devices == null) continue;
            for (int j = 0; j < devices.length(); j++) {
                JSONObject entry = devices.optJSONObject(j);
                if (entry != null && device.equals(entry.optString("id")) && entry.has("current")
                        && entry.optBoolean("current") == local) return true;
            }
        }
        return false;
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
                .setNegativeButton(tr("取消"), null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    data.saveHiddenFloating(hidden);
                    updateAssetChoices();
                }).show();
    }

    private void showInvitation() {
        EditText code = new EditText(activity);
        code.setSingleLine(true);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setHint(tr("12 位邀请码"));
        code.setTypeface(android.graphics.Typeface.MONOSPACE);
        code.setTextSize(16);
        LinearLayout field = ui.column();
        field.setPadding(dp(24), dp(8), dp(24), 0);
        field.addView(code);
        AlertDialog prompt = new AlertDialog.Builder(activity)
                .setTitle(tr("填写好友邀请码"))
                .setMessage(tr("首次打开后 24 小时内填码并用 Telegram 登录。每个新账号和设备只能接受一次邀请。"))
                .setView(field)
                .setNegativeButton(tr("取消"), null)
                .setPositiveButton(tr("确认邀请"), null).show();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = code.getText().toString().trim();
            if (!value.matches("[0-9a-fA-F]{12}")) {
                code.setError(tr("12 位邀请码"));
                return;
            }
            activity.registerOpen(value);
            prompt.dismiss();
        });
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

    private void reflectOverlayStyle(Switch style, Switch lock, TextView anchored) {
        boolean capsule = style.isChecked();
        String railLabel = tr(DisplayOptions.OverlayStyle.RAIL.label);
        String islandLabel = tr(DisplayOptions.OverlayStyle.CAPSULE.label);
        SpannableStringBuilder title = new SpannableStringBuilder(tr("悬浮样式")).append("   ");
        int start = title.length();
        title.append(railLabel).append(" / ").append(islandLabel);
        int end = title.length();
        int span = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        title.setSpan(new RelativeSizeSpan(.87f), start, end, span);
        title.setSpan(new ForegroundColorSpan(capsule ? ui.secondary : ui.accent), start, start + railLabel.length(), span);
        title.setSpan(new ForegroundColorSpan(capsule ? ui.accent : ui.secondary), end - islandLabel.length(), end, span);
        style.setText(title);
        if (Build.VERSION.SDK_INT >= 30) style.setStateDescription(capsule ? islandLabel : railLabel);
        lock.setVisibility(capsule ? GONE : VISIBLE);
        anchored.setVisibility(capsule ? VISIBLE : GONE);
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
