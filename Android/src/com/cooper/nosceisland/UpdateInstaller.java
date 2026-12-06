package com.cooper.nosceisland;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UpdateInstaller extends BroadcastReceiver {
    static final String SESSION = "com.cooper.nosceisland.UPDATE_SESSION";
    private static final int MAX_APK_BYTES = 100 * 1024 * 1024;
    private static final String FILE = "island-update.apk";

    @Override public void onReceive(Context context, Intent intent) {
        AndroidUpdates.installResult(context, intent);
    }

    interface DownloadProgress {
        // A negative received count marks the verification step.
        void changed(int received, int expected);
    }

    static int prepare(Context context, AndroidUpdates.Release release, AtomicBoolean cancelled,
                       DownloadProgress progress) throws Exception {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        // Remove a partial session left by a killed download. Committed sessions belong to the system.
        for (PackageInstaller.SessionInfo previous : installer.getMySessions()) {
            if (!previous.isActive() && !previous.isSealed()) abandon(context, previous.getSessionId());
        }
        File file = new File(context.getCacheDir(), FILE);
        int id = -1;
        try {
            download(release, file, cancelled, progress);
            PackageInfo archive = context.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
            PackageInfo current = AndroidUpdates.installedPackage(context);
            if (archive == null || current == null || !context.getPackageName().equals(archive.packageName)
                    || AndroidUpdates.versionCode(archive) != release.code
                    || !release.version.equals(archive.versionName)
                    || release.code <= AndroidUpdates.versionCode(current)) {
                throw new IOException("Unexpected update APK");
            }

            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(context.getPackageName());
            params.setSize(file.length());
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            }
            id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id);
                    InputStream source = new FileInputStream(file);
                    OutputStream target = session.openWrite("base.apk", 0, file.length())) {
                transfer(source, target, cancelled, null, null, -1);
                session.fsync(target);
            }
            return id;
        } catch (Exception error) {
            abandon(context, id);
            throw error;
        } finally {
            file.delete();
        }
    }

    private static void download(AndroidUpdates.Release release, File output, AtomicBoolean cancelled,
                                 DownloadProgress progress) throws Exception {
        HttpURLConnection connection = AndroidUpdates.connect(release.path);
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("APK unavailable");
            int length = connection.getContentLength();
            if (length > MAX_APK_BYTES) throw new IOException("Oversized APK");
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream input = connection.getInputStream(); OutputStream target = new FileOutputStream(output)) {
                transfer(input, target, cancelled, hash, progress, length);
            }
            progress.changed(-1, length);
            byte[] expected = new byte[32];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = (byte) Integer.parseInt(release.digest.substring(i * 2, i * 2 + 2), 16);
            }
            if (output.length() == 0 || (length >= 0 && output.length() != length)
                    || !MessageDigest.isEqual(hash.digest(), expected)) throw new IOException("APK verification failed");
        } finally {
            connection.disconnect();
        }
    }

    private static void transfer(InputStream source, OutputStream target, AtomicBoolean cancelled,
                                 MessageDigest digest, DownloadProgress progress, int expected) throws IOException {
        byte[] buffer = new byte[32_768];
        int total = 0;
        long lastProgress = 0;
        for (int length; (length = source.read(buffer)) != -1;) {
            total += length;
            if (cancelled.get() || total > MAX_APK_BYTES) throw new IOException("Transfer stopped");
            target.write(buffer, 0, length);
            if (digest != null) digest.update(buffer, 0, length);
            if (progress != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastProgress >= 150 || total == expected) {
                    progress.changed(total, expected);
                    lastProgress = now;
                }
            }
        }
    }

    static void commit(Context context, int id) throws IOException {
        Intent target = new Intent(context, UpdateInstaller.class).putExtra(SESSION, id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent callback = PendingIntent.getBroadcast(context, id, target, flags);
        try (PackageInstaller.Session session = context.getPackageManager().getPackageInstaller().openSession(id)) {
            session.commit(callback.getIntentSender());
        }
    }

    static void abandon(Context context, int id) {
        if (id < 0) return;
        try {
            context.getPackageManager().getPackageInstaller().abandonSession(id);
        } catch (IllegalArgumentException | SecurityException ignored) { }
    }
}
