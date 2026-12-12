package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class AndroidUpdates {
    private static final String WEBSITE = "https://island.nosce.xyz";
    private static final long AUTO_INTERVAL = 6 * 60 * 60 * 1000L;
    private static final long RETRY_INTERVAL = 60_000;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final int INSTALL_PERMISSION = 53;

    // UI state is used only on the main thread. A download survives Activity recreation.
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static boolean checking;
    private static boolean manualCheck;
    private static boolean checkFeedback;
    private static long nextAutoCheck;
    private static final List<Consumer<Boolean>> checkCompletions = new ArrayList<>();
    private static AlertDialog releaseDialog;
    private static Release displayedRelease;
    private static Release availableRelease;
    private static boolean waitingForPermission;
    private static Release offer;
    private static Release permissionRelease;
    private static AtomicBoolean download;
    private static AlertDialog progress;
    private static LinearLayout offerControls;
    private static ProgressBar downloadBar;
    private static TextView downloadLabel;
    private static int receivedBytes, expectedBytes;
    private static int preparedSession = -1;
    private static int installingSession = -1;
    private static Intent confirmation;

    private AndroidUpdates() { }

    static final class Release {
        final String version;
        final long code;
        final String path;
        final String digest;
        final JSONObject notesByLanguage;
        final JSONArray defaultNotes;

        Release(JSONObject input) throws Exception {
            version = input.getString("version");
            code = input.getLong("version_code");
            path = input.getString("path");
            digest = input.getString("sha256");
            if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+-beta\\.[0-9]+") || code <= 0
                    || !path.equals("/site-assets/Nosce-Island-Android-" + version + ".apk")
                    || !digest.matches("[a-f0-9]{64}")) {
                throw new IOException("Unexpected Android release metadata");
            }
            defaultNotes = input.optJSONArray("notes");
            notesByLanguage = input.optJSONObject("notes_i18n");
        }

        List<String> notes(Context context) {
            String language = IslandLanguage.code(context);
            JSONArray changes = "zh".equals(language) ? defaultNotes
                    : notesByLanguage == null ? null : notesByLanguage.optJSONArray(language);
            if (changes == null && notesByLanguage != null) changes = notesByLanguage.optJSONArray("en");
            List<String> notes = new ArrayList<>();
            for (int i = 0; changes != null && i < changes.length() && notes.size() < 5; i++) {
                Object value = changes.opt(i);
                if (!(value instanceof String)) continue;
                String note = ((String) value).trim();
                if (!note.isEmpty() && note.length() <= 160) notes.add(note);
            }
            return notes;
        }
    }

    static String versionName(Activity activity) {
        PackageInfo info = installedPackage(activity);
        return info == null ? "—" : info.versionName;
    }

    static String availableVersion(Context context) {
        PackageInfo installed = installedPackage(context);
        return availableRelease != null && installed != null && availableRelease.code > versionCode(installed)
                ? availableRelease.version : null;
    }

    static void focus(Activity activity, boolean automatic) {
        foreground = new WeakReference<>(activity);
        if (confirmation != null) {
            Intent prompt = confirmation;
            confirmation = null;
            try {
                activity.startActivity(prompt);
            } catch (RuntimeException error) {
                UpdateInstaller.abandon(activity, installingSession);
                installingSession = -1;
                toast(activity, IslandLanguage.text(activity, "无法打开系统安装窗口，请重新检查更新"));
            }
            return;
        }
        if (preparedSession >= 0) {
            install(activity);
            return;
        }
        if (download != null) {
            if (!download.get() && !showingInlineProgress(activity)
                    && (progress == null || progress.getOwnerActivity() != activity)) {
                showProgress(activity);
            }
            return;
        }
        if (offer != null) {
            showOffer(activity);
            return;
        }
        if (automatic && releaseDialog == null) check(activity, false);
    }

    static void check(Activity activity, boolean manual) {
        if (manual && !waitingForPermission && installingSession < 0) focus(activity, false);
        if (manual && !updateBusy() && availableVersion(activity) != null) {
            offer = availableRelease;
            focus(activity, false);
            return;
        }
        requestCheck(activity, manual, manual, null);
    }

    static void refresh(Activity activity, Consumer<Boolean> completion) {
        requestCheck(activity, true, false, completion);
    }

    private static boolean updateBusy() {
        return offer != null || releaseDialog != null || download != null || preparedSession >= 0
                || waitingForPermission || installingSession >= 0;
    }

    private static void requestCheck(Activity activity, boolean explicit, boolean manual,
                                     Consumer<Boolean> completion) {
        if (updateBusy()) {
            if (completion != null) completion.accept(false);
            return;
        }
        // Data pulls bypass the auto interval. Only Settings requests a status toast.
        boolean feedback = manual || completion != null;
        if (checking) {
            manualCheck |= manual;
            checkFeedback |= feedback;
            if (completion != null) checkCompletions.add(completion);
            return;
        }
        if (!explicit && SystemClock.elapsedRealtime() < nextAutoCheck) return;
        checking = true;
        manualCheck = manual;
        checkFeedback = feedback;
        if (completion != null) checkCompletions.add(completion);
        if (manual) toast(activity, IslandLanguage.text(activity, "正在检查更新"));
        Context context = activity.getApplicationContext();
        WORKER.execute(() -> {
            Release release;
            try { release = fetch(); }
            catch (Exception error) { release = null; }
            Release result = release;
            activity.runOnUiThread(() -> finishCheck(context, result));
        });
    }

    private static void finishCheck(Context context, Release release) {
        checking = false;
        Activity activity = activeActivity();
        PackageInfo current = installedPackage(context);
        boolean success = release != null && current != null;
        if (!success) {
            nextAutoCheck = SystemClock.elapsedRealtime() + RETRY_INTERVAL;
            if (checkFeedback && activity != null) toast(activity, IslandLanguage.text(activity, "暂时无法检查更新"));
        } else {
            nextAutoCheck = SystemClock.elapsedRealtime() + AUTO_INTERVAL;
            availableRelease = release.code > versionCode(current) ? release : null;
            Activity owner = foreground.get();
            if (owner instanceof MainActivity && !owner.isDestroyed()) ((MainActivity) owner).reflectAvailableUpdate();
            if (availableRelease == null) {
                if (checkFeedback && activity != null) toast(activity, IslandLanguage.text(activity, "已是最新版本"));
            } else if (!updateBusy() && (manualCheck || release.code != context
                    .getSharedPreferences("app_updates", Context.MODE_PRIVATE).getLong("announced_version", 0))) {
                offer = release;
                if (activity != null) showOffer(activity);
            }
        }
        for (Consumer<Boolean> completion : checkCompletions) completion.accept(success);
        checkCompletions.clear();
    }

    private static void showOffer(Activity activity) {
        Release release = offer;
        offer = null;
        activity.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
                .edit().putLong("announced_version", release.code).apply();
        displayedRelease = release;
        IslandUi ui = new IslandUi(activity);
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(6));
        List<String> notes = release.notes(activity);
        if (notes.isEmpty()) {
            content.addView(ui.text(IslandLanguage.text(activity, "此版本包含功能改进和问题修复。"), 15, ui.ink, false));
        } else {
            for (String note : notes) {
                TextView line = ui.text("•  " + note, 15, ui.ink, false);
                line.setLineSpacing(ui.dp(3), 1f);
                ui.add(content, line, 6);
            }
        }
        offerControls = ui.column();
        ui.add(content, offerControls, 20);
        UpdateSwipeControl slider = new UpdateSwipeControl(activity, ui, () -> requestUpdate(activity, release));
        offerControls.addView(slider, new LinearLayout.LayoutParams(-1, ui.dp(52)));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "发现新版本 ") + release.version)
                .setView(content).setNegativeButton(IslandLanguage.text(activity, "稍后"), null).create();
        releaseDialog = dialog;
        dialog.setOwnerActivity(activity);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(ignored -> {
            if (releaseDialog == dialog) {
                releaseDialog = null;
                displayedRelease = null;
                offerControls = null;
                if (progress == null) { downloadBar = null; downloadLabel = null; }
            }
        });
        dialog.show();
    }

    private static void requestUpdate(Activity activity, Release release) {
        if (waitingForPermission || download != null) return;
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            startDownload(activity, release);
            return;
        }
        new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "允许 Nosce Island 安装更新"))
                .setMessage(IslandLanguage.text(activity, "首次应用内更新时，请在系统设置中允许来自 Nosce Island 的安装。"))
                .setPositiveButton(IslandLanguage.text(activity, "打开系统设置"), (dialog, button) -> {
                    try {
                        permissionRelease = release;
                        waitingForPermission = true;
                        activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName())), INSTALL_PERMISSION);
                    } catch (RuntimeException error) {
                        permissionRelease = null;
                        waitingForPermission = false;
                        toast(activity, IslandLanguage.text(activity, "请在系统设置中允许 Nosce Island 安装更新"));
                    }
                }).setNegativeButton(IslandLanguage.text(activity, "取消"), null).show();
    }

    static void activityResult(Activity activity, int requestCode) {
        if (requestCode != INSTALL_PERMISSION || !waitingForPermission) return;
        Release release = permissionRelease;
        permissionRelease = null;
        waitingForPermission = false;
        if (activity.getPackageManager().canRequestPackageInstalls()) startDownload(activity, release);
        else showRetry(activity, release, "未授权安装，更新已取消");
    }

    private static void startDownload(Activity activity, Release release) {
        if (download != null || preparedSession >= 0 || installingSession >= 0) return;
        Context context = activity.getApplicationContext();
        AtomicBoolean cancelled = new AtomicBoolean();
        download = cancelled;
        receivedBytes = 0;
        expectedBytes = 0;
        showProgress(activity);
        WORKER.execute(() -> {
            int session;
            try {
                session = UpdateInstaller.prepare(context, release, cancelled, (received, expected) ->
                        activity.runOnUiThread(() -> {
                            if (download != cancelled || cancelled.get()) return;
                            receivedBytes = received;
                            expectedBytes = expected;
                            renderDownload();
                        }));
            } catch (Exception error) {
                session = -1;
            }
            int result = session;
            activity.runOnUiThread(() -> finishDownload(context, release, cancelled, result));
        });
    }

    private static boolean showingInlineProgress(Activity activity) {
        return releaseDialog != null && releaseDialog.getOwnerActivity() == activity && downloadBar != null;
    }

    private static void showProgress(Activity activity) {
        IslandUi ui = new IslandUi(activity);
        downloadLabel = ui.text("", 14, ui.ink, true);
        downloadBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        downloadBar.setMax(100);
        LinearLayout panel = ui.column();
        panel.addView(downloadLabel);
        ui.add(panel, downloadBar, 8);
        AtomicBoolean cancelled = download;

        if (releaseDialog != null && releaseDialog.getOwnerActivity() == activity && offerControls != null) {
            offerControls.removeAllViews();
            offerControls.addView(panel);
            releaseDialog.setCancelable(false);
            releaseDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(View.GONE);
            ui.add(offerControls, ui.button(IslandLanguage.text(activity, "取消下载"), 13, () -> cancelled.set(true)), 6);
        } else {
            if (progress != null) progress.dismiss();
            panel.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(8));
            progress = new AlertDialog.Builder(activity).setView(panel)
                    .setNegativeButton(IslandLanguage.text(activity, "取消下载"), (dialog, button) -> cancelled.set(true)).create();
            progress.setOwnerActivity(activity);
            progress.setCanceledOnTouchOutside(false);
            progress.setOnCancelListener(dialog -> cancelled.set(true));
            progress.show();
        }
        renderDownload();
    }

    private static void renderDownload() {
        if (downloadLabel == null || downloadBar == null) return;
        Context context = downloadLabel.getContext();
        boolean verifying = receivedBytes < 0;
        boolean measurable = !verifying && expectedBytes > 0;
        int percent = measurable ? Math.min(100, (int) (100L * receivedBytes / expectedBytes)) : 0;
        String title = IslandLanguage.text(context, verifying ? "正在验证更新…" : "正在下载更新");
        downloadLabel.setText(measurable ? title + " " + percent + "%" : title);
        downloadBar.setIndeterminate(!measurable);
        if (measurable) downloadBar.setProgress(percent);
    }

    private static void showRetry(Activity activity, Release release, String reason) {
        String message = IslandLanguage.text(activity, reason);
        if (release == null || offerControls == null || releaseDialog == null
                || releaseDialog.getOwnerActivity() != activity) {
            toast(activity, message);
            return;
        }
        IslandUi ui = new IslandUi(activity);
        offerControls.removeAllViews();
        offerControls.addView(ui.text(message, 14, ui.ink, false));
        ui.add(offerControls, ui.button(IslandLanguage.text(activity, "重试更新"), 14,
                () -> requestUpdate(activity, release)), 8);
        releaseDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setVisibility(View.VISIBLE);
        releaseDialog.setCancelable(true);
        downloadBar = null;
        downloadLabel = null;
    }

    static void destroyed(Activity activity) {
        if (releaseDialog != null && releaseDialog.getOwnerActivity() == activity) {
            if (activity.isChangingConfigurations() && download == null && !waitingForPermission) offer = displayedRelease;
            releaseDialog.dismiss();
            releaseDialog = null;
            displayedRelease = null;
        }
        if (progress != null && progress.getOwnerActivity() == activity) {
            progress.dismiss();
            progress = null;
            downloadLabel = null;
            downloadBar = null;
        }
    }

    private static void finishDownload(Context context, Release release, AtomicBoolean cancelled, int session) {
        download = null;
        Activity activity = activeActivity();
        if (activity == null) activity = visibleOwner(releaseDialog != null ? releaseDialog : progress);
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
        downloadLabel = null;
        downloadBar = null;
        if (cancelled.get() || session < 0) {
            UpdateInstaller.abandon(context, session);
            String reason = cancelled.get() ? "已取消更新" : "下载或校验失败，请重试";
            if (activity != null) showRetry(activity, release, reason);
            else if (!cancelled.get()) offer = release;
            return;
        }
        if (releaseDialog != null) releaseDialog.dismiss();
        preparedSession = session;
        if (activity != null) install(activity);
    }

    private static Activity visibleOwner(AlertDialog dialog) {
        if (dialog == null || !dialog.isShowing()) return null;
        Activity owner = dialog.getOwnerActivity();
        return owner != null && !owner.isFinishing() && !owner.isDestroyed()
                && dialog.getWindow() != null && dialog.getWindow().getDecorView().hasWindowFocus() ? owner : null;
    }

    private static void install(Activity activity) {
        int session = preparedSession;
        preparedSession = -1;
        installingSession = session;
        try {
            UpdateInstaller.commit(activity, session);
        } catch (IOException | RuntimeException error) {
            UpdateInstaller.abandon(activity, session);
            installingSession = -1;
            toast(activity, IslandLanguage.text(activity, "无法安装更新，请检查系统安装权限后重试"));
        }
    }

    static void installResult(Context context, Intent result) {
        int session = result.getIntExtra(UpdateInstaller.SESSION, -1);
        if (session != installingSession && installingSession >= 0) return;
        int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent systemPrompt = result.getParcelableExtra(Intent.EXTRA_INTENT);
            if (systemPrompt != null) {
                installingSession = session;
                confirmation = systemPrompt;
                Activity activity = activeActivity();
                if (activity != null) focus(activity, false);
                return;
            }
        }
        installingSession = -1;
        confirmation = null;
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            toast(context, IslandLanguage.text(context, "已取消更新"));
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            toast(context, IslandLanguage.text(context, "安装更新失败，请重新检查更新"));
        }
    }

    private static Activity activeActivity() {
        Activity activity = foreground.get();
        return activity != null && activity.hasWindowFocus() && !activity.isFinishing() && !activity.isDestroyed()
                ? activity : null;
    }

    static HttpURLConnection connect(String path) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(WEBSITE + path).openConnection();
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(10_000);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        return connection;
    }

    private static Release fetch() throws Exception {
        HttpURLConnection connection = connect("/site-assets/android-release.json");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("Release unavailable");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (bytes.size() + read > 32768) throw new IOException("Oversized release manifest");
                    bytes.write(buffer, 0, read);
                }
                return new Release(new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8)));
            }
        } finally {
            connection.disconnect();
        }
    }

    static PackageInfo installedPackage(Context context) {
        try { return context.getPackageManager().getPackageInfo(context.getPackageName(), 0); }
        catch (PackageManager.NameNotFoundException error) { return null; }
    }

    static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }
}
