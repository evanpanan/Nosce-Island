package com.cooper.nosceisland;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class BenefitClient {
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final String ORIGIN = "https://nosce-island.vercel.app";
    private static final String DEVICE = "https://www.nosce.xyz/api/island/device";
    private static final String DEVICE_KEY = "nosce-device-v2";
    private static final String DEVICE_UNTIL = "nosce-access-v2";
    private static final String DEVICE_CHECKED = "nosce-checked-v2";
    private static final String PREFS = "island-benefits";
    private static final String TOKEN = "installation-token";
    private static final String ACCESS_UNTIL = "access-until";
    private static final String LINK_UNTIL = "nosce-link-until-v2";
    private final SharedPreferences preferences;
    private final Context app;

    static final class Failure extends IOException {
        final int status;
        Failure(int status) { super("Island benefit service: " + status); this.status = status; }
    }

    BenefitClient(Context context) {
        app = context.getApplicationContext();
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static final int DISPLAY_LIMIT = 8;

    static int floatingLimit(Context context) { return hasPremiumAccess(context) ? DISPLAY_LIMIT : 1; }

    static boolean hasPremiumAccess(Context context) {
        long expiry = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(ACCESS_UNTIL, 0);
        long member = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(DEVICE_UNTIL, 0);
        return Math.max(expiry, member) > System.currentTimeMillis();
    }

    void observeAccess(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    void stopObservingAccess(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }

    boolean needsRecovery() {
        return needsRecovery(preferences.contains(DEVICE_KEY), preferences.contains(DEVICE_UNTIL),
                preferences.getLong(DEVICE_UNTIL, 0), System.currentTimeMillis());
    }

    // A previous empty response disables timed renewal, but wake/reconnect can check again.
    static boolean needsRecovery(boolean linked, boolean checked, long until, long now) {
        return linked && checked && until <= now;
    }

    long overlayRenewalDelay() {
        return renewalDelay(preferences.contains(DEVICE_KEY), preferences.getLong(DEVICE_UNTIL, 0),
                preferences.getLong(DEVICE_CHECKED, 0), System.currentTimeMillis());
    }

    // No background login attempts. Only renew an existing device grant, including
    // one that expired while the service was suspended or the network was offline.
    static long renewalDelay(boolean linked, long until, long checked, long now) {
        if (!linked || until <= 0) return -1;
        long lead = Math.min(90_000L, Math.max(0L, until - checked) / 2);
        return Math.min(60_000L, Math.max(0L, until - now - lead));
    }

    long linkDeadline() { return preferences.getLong(LINK_UNTIL, 0); }
    void clearLink() { preferences.edit().remove(LINK_UNTIL).apply(); }

    JSONObject refresh() throws IOException, JSONException {
        String key = preferences.getString(DEVICE_KEY, null);
        if (key == null) {
            return new JSONObject().put("nosceAvailable", true).put("deviceLimit", 4);
        }
        return rememberDevice(deviceRequest("", "GET", null));
    }

    private JSONObject deviceRequest(String suffix, String method, JSONObject payload) throws IOException, JSONException {
        String key = preferences.getString(DEVICE_KEY, null);
        if (key == null) throw new Failure(401);
        return send(DEVICE + suffix, method, payload, key);
    }

    private JSONObject rememberDevice(JSONObject result) {
        long expiry = (long) (result.optDouble("accessUntil", 0) * 1000);
        preferences.edit().putLong(DEVICE_UNTIL, expiry).putLong(DEVICE_CHECKED, System.currentTimeMillis()).apply();
        return result;
    }

    private void ensureKey() throws IOException {
        if (!preferences.contains(DEVICE_KEY)) {
            byte[] bytes = new byte[32];
            new java.security.SecureRandom().nextBytes(bytes);
            String key = String.format(java.util.Locale.ROOT, "%064x", new java.math.BigInteger(1, bytes));
            if (!preferences.edit().putString(DEVICE_KEY, key).commit()) throw new IOException("Device key unavailable");
        }
    }

    static String referralHash(String id) {
        if (id == null || id.isEmpty()) return null;
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("nosce-island/referral/v1/android/" + id).getBytes(StandardCharsets.UTF_8));
            return String.format(java.util.Locale.ROOT, "%064x", new java.math.BigInteger(1, bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private String deviceHash() {
        return referralHash(android.provider.Settings.Secure.getString(app.getContentResolver(),
                android.provider.Settings.Secure.ANDROID_ID));
    }

    static String invitationNotice(String state) {
        switch (state) {
            case "pending": return "邀请码已保存。请在「设置 → 高级权益」用 Telegram 登录，完成邀请。";
            case "accepted": return "邀请成功，好友的设备已解锁。";
            case "rejected": return "邀请码无效或本机不符合条件。";
            default: return null;
        }
    }

    String registerOpen(String code) throws IOException, JSONException {
        if (code == null && preferences.getBoolean("first-open", false)) return null;
        ensureKey();
        String state = null;
        try {
            JSONObject body = new JSONObject();
            if (code != null) {
                String hash = deviceHash();
                if (hash == null) throw new IOException("Missing device identifier");
                body.put("code", code).put("deviceHash", hash);
            }
            state = deviceRequest("/open", "POST", body).optString("invitationState");
        } catch (Failure failure) {
            if (code != null || failure.status != 409) throw failure;
        }
        preferences.edit().putBoolean("first-open", true).apply();
        return state;
    }

    org.json.JSONArray syncWatchlist(String account, String baseline, org.json.JSONArray items)
            throws IOException, JSONException {
        JSONObject body = new JSONObject().put("account", account).put("items", items);
        if (baseline != null) body.put("base", new org.json.JSONArray(baseline));
        try {
            return deviceRequest("/watchlist", "POST", body).getJSONArray("items");
        } catch (Failure failure) {
            if (failure.status != 422) throw failure;
            for (String key : new String[]{"base", "items"}) {
                org.json.JSONArray rows = body.optJSONArray(key);
                if (rows == null) continue;
                org.json.JSONArray synced = new org.json.JSONArray();
                for (int i = 0; i < rows.length(); i++) {
                    String id = rows.getString(i);
                    if (!id.startsWith("okx:")) synced.put(id);
                }
                body.put(key, synced);
            }
            org.json.JSONArray remote = deviceRequest("/watchlist", "POST", body).getJSONArray("items");
            java.util.List<String> result = new java.util.ArrayList<>();
            for (int i = 0; i < remote.length(); i++) result.add(remote.getString(i));
            for (int i = 0; i < items.length(); i++) {
                String id = items.getString(i);
                if (id.startsWith("okx:") && !result.contains(id)) result.add(Math.min(i, result.size()), id);
            }
            return new org.json.JSONArray(result);
        }
    }

    JSONObject invitationCard(String account) throws IOException, JSONException {
        JSONObject card = deviceRequest("/invitations", "POST", new JSONObject().put("account", account));
        if (!card.has("code") || inviteLink(card.isNull("code") ? null : card.getString("code")) == null)
            throw new IOException("Invalid invitation");
        return card;
    }

    static String inviteLink(String code) {
        if (code == null) return "https://island.nosce.xyz/#download";
        return code.matches("[a-fA-F0-9]{12}") ? "https://island.nosce.xyz/invite?invite=" + code : null;
    }

    JSONObject startLogin(boolean qr) throws IOException, JSONException {
        ensureKey();
        JSONObject result = deviceRequest("/start", "POST", new JSONObject().put("label", "Android")
                .put("deviceHash", deviceHash()).put("mode", qr ? "qr" : "telegram"));
        preferences.edit().putLong(LINK_UNTIL, (long) (result.getDouble("expiresAt") * 1000)).apply();
        return result;
    }

    JSONObject cancelLogin() throws IOException, JSONException {
        deviceRequest("/cancel", "POST", null);
        clearLink();
        return refresh();
    }

    JSONObject finishLogin() throws IOException, JSONException {
        JSONObject result = rememberDevice(deviceRequest("/finish", "POST", null));
        clearLink();
        return result;
    }

    JSONObject remove(String account, String device) throws IOException, JSONException {
        return rememberDevice(deviceRequest("/" + account + "/" + device, "DELETE", null));
    }

    private JSONObject remember(JSONObject result) {
        preferences.edit().putLong(ACCESS_UNTIL, (long) (result.optDouble("accessUntil", 0) * 1000)).apply();
        return result;
    }

    JSONObject call(String path, String method, JSONObject body) throws IOException, JSONException {
        String token = preferences.getString(TOKEN, null);
        if (token == null) {
            token = request("/v1/installations", "POST", null, null).getString("token");
            preferences.edit().putString(TOKEN, token).apply();
        }
        try {
            return request(path, method, body, token);
        } catch (Failure error) {
            if (error.status == 401) preferences.edit().remove(TOKEN).remove(ACCESS_UNTIL).apply();
            throw error;
        }
    }

    private static JSONObject request(String path, String method, JSONObject payload, String token)
            throws IOException, JSONException {
        return send(ORIGIN + path, method, payload, token);
    }

    private static JSONObject send(String url, String method, JSONObject payload, String token)
            throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(8000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (payload != null) {
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream stream = connection.getOutputStream()) { stream.write(bytes); }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new Failure(status);
            try (InputStream stream = connection.getInputStream();
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int size;
                while ((size = stream.read(buffer)) != -1) {
                    if (bytes.size() + size > 262_144) throw new IOException("Benefit response too large");
                    bytes.write(buffer, 0, size);
                }
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally {
            connection.disconnect();
        }
    }
}
