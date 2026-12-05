package com.cooper.nosceisland;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AndroidUpdates {
    private static final String WEBSITE = "https://island.nosce.xyz";
    private static final long AUTO_INTERVAL = 6 * 60 * 60 * 1000L;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    private AndroidUpdates() { }

    static String versionName(Activity activity) {
        PackageInfo info = installedPackage(activity);
        return info == null ? "—" : info.versionName;
    }

    static void check(Activity activity, boolean manual) {
        SharedPreferences settings = DisplayOptions.settings(activity);
        long now = System.currentTimeMillis();
        if (!manual && now - settings.getLong("last_update_attempt", 0) < AUTO_INTERVAL) return;
        settings.edit().putLong("last_update_attempt", now).apply();
        if (manual) toast(activity, "正在检查更新");
        WORKER.execute(() -> {
            try {
                JSONObject release = fetch();
                String version = release.getString("version");
                long code = release.getLong("version_code");
                String name = "Nosce-Island-Android-" + version + ".apk";
                String expected = "/site-assets/" + name;
                if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+-beta\\.[0-9]+") || code <= 0
                        || !expected.equals(release.getString("path"))
                        || !release.getString("sha256").matches("[a-f0-9]{64}")) {
                    throw new IOException("Unexpected Android release metadata");
                }
                PackageInfo info = installedPackage(activity);
                if (info == null) throw new IOException("Installed version unavailable");
                long current = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
                activity.runOnUiThread(() -> {
                    if (!activity.hasWindowFocus() || activity.isFinishing() || activity.isDestroyed()) return;
                    if (code > current) showOffer(activity, settings, version, code, expected, manual);
                    else if (manual) toast(activity, "已是最新版本");
                });
            } catch (Exception error) {
                if (manual) activity.runOnUiThread(() -> toast(activity, "暂时无法检查更新"));
            }
        });
    }

    private static void showOffer(Activity activity, SharedPreferences settings, String version,
                                  long code, String path, boolean manual) {
        if (!manual && settings.getLong("last_update_offer", 0) == code) return;
        settings.edit().putLong("last_update_offer", code).apply();
        new AlertDialog.Builder(activity).setTitle("发现新版本 " + version)
                .setMessage("通过官网下载 APK，安装后保留现有自选和设置。")
                .setPositiveButton("下载更新", (dialog, button) -> {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(WEBSITE + path)));
                    } catch (ActivityNotFoundException error) {
                        toast(activity, "请在浏览器打开 Nosce Island 官网");
                    }
                }).setNegativeButton("稍后", null).show();
    }

    private static JSONObject fetch() throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(WEBSITE + "/site-assets/android-release.json").openConnection();
        try {
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(5_000);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            if (connection.getResponseCode() != 200) throw new IOException("Android release unavailable");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (bytes.size() + read > 32768) throw new IOException("Oversized release manifest");
                    bytes.write(buffer, 0, read);
                }
                return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static PackageInfo installedPackage(Activity activity) {
        try { return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0); }
        catch (PackageManager.NameNotFoundException error) { return null; }
    }
    private static void toast(Activity activity, String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }
}
