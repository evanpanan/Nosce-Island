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
    private static long nextAutoCheck;
    private static long shownCode;
    private static AlertDialog releaseDialog;
    private static Release displayedRelease;
    private static boolean waitingForPermission;
    private static Release offer;
    private static Release permissionRelease;
    private static AtomicBoolean download;
    private static AlertDialog progress;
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
            if (!download.get() && (progress == null || progress.getOwnerActivity() != activity)) {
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
        if (download != null || preparedSession >= 0 || waitingForPermission || installingSession >= 0) return;
        if (offer != null || releaseDialog != null) return;
        if (checking) {
            manualCheck |= manual;
            return;
        }
        if (!manual && SystemClock.elapsedRealtime() < nextAutoCheck) return;
        checking = true;
        manualCheck = manual;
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
        if (release == null || current == null) {
            nextAutoCheck = SystemClock.elapsedRealtime() + RETRY_INTERVAL;
            if (manualCheck && activity != null) toast(activity, IslandLanguage.text(activity, "暂时无法检查更新"));
            return;
        }
        nextAutoCheck = SystemClock.elapsedRealtime() + AUTO_INTERVAL;
        if (release.code <= versionCode(current)) {
            if (manualCheck && activity != null) toast(activity, IslandLanguage.text(activity, "已是最新版本"));
            return;
        }
        if (manualCheck || shownCode != release.code) {
            offer = release;
            if (activity != null) showOffer(activity);
        }
    }

    private static void showOffer(Activity activity) {
        Release release = offer;
        offer = null;
        shownCode = release.code;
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
        UpdateSwipeControl slider = new UpdateSwipeControl(activity, ui, () -> {
            AlertDialog dialog = releaseDialog;
            if (dialog == null) return;
            dialog.dismiss();
            requestUpdate(activity, release);
        });
        LinearLayout.LayoutParams sliderLayout = new LinearLayout.LayoutParams(-1, ui.dp(52));
        sliderLayout.topMargin = ui.dp(20);
        content.addView(slider, sliderLayout);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "发现新版本 ") + release.version)
                .setView(content).setNegativeButton(IslandLanguage.text(activity, "稍后"), null).create();
        releaseDialog = dialog;
        dialog.setOwnerActivity(activity);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(ignored -> {
            if (releaseDialog == dialog) {
                releaseDialog = null;
                displayedRelease = null;
            }
        });
        dialog.show();
    }

    private static void requestUpdate(Activity activity, Release release) {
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
        else toast(activity, IslandLanguage.text(activity, "未授权安装，更新已取消"));
    }

    private static void startDownload(Activity activity, Release release) {
        if (download != null || preparedSession >= 0 || installingSession >= 0) return;
        Context context = activity.getApplicationContext();
        AtomicBoolean cancelled = new AtomicBoolean();
        download = cancelled;
        showProgress(activity);
        WORKER.execute(() -> {
            int session;
            try {
                session = UpdateInstaller.prepare(context, release, cancelled);
            } catch (Exception error) {
                session = -1;
            }
            int result = session;
            activity.runOnUiThread(() -> finishDownload(context, cancelled, result));
        });
    }

    private static void showProgress(Activity activity) {
        if (progress != null) progress.dismiss();
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        AtomicBoolean cancelled = download;
        progress = new AlertDialog.Builder(activity).setTitle(IslandLanguage.text(activity, "正在下载更新"))
                .setMessage(IslandLanguage.text(activity, "下载完成后会打开系统安装确认。")).setView(bar)
                .setNegativeButton(IslandLanguage.text(activity, "取消下载"), (dialog, button) -> cancelled.set(true)).create();
        progress.setOwnerActivity(activity);
        progress.setCanceledOnTouchOutside(false);
        progress.setOnCancelListener(dialog -> cancelled.set(true));
        progress.show();
    }

    static void destroyed(Activity activity) {
        if (releaseDialog != null && releaseDialog.getOwnerActivity() == activity) {
            if (activity.isChangingConfigurations()) offer = displayedRelease;
            releaseDialog.dismiss();
            releaseDialog = null;
            displayedRelease = null;
        }
        if (progress != null && progress.getOwnerActivity() == activity) {
            progress.dismiss();
            progress = null;
        }
    }

    private static void finishDownload(Context context, AtomicBoolean cancelled, int session) {
        download = null;
        Activity activity = activeActivity();
        // The progress dialog holds window focus while the activity is still visible.
        if (activity == null && progress != null && progress.isShowing()) {
            Activity owner = progress.getOwnerActivity();
            if (owner != null && owner.getWindow().getDecorView().isShown()
                    && progress.getWindow().getDecorView().hasWindowFocus()) activity = owner;
        }
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
        if (cancelled.get()) {
            UpdateInstaller.abandon(context, session);
            return;
        }
        if (session < 0) {
            toast(context, IslandLanguage.text(context, "下载或校验失败，请重新检查更新"));
            return;
        }
        preparedSession = session;
        if (activity != null) install(activity);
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
