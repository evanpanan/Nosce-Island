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
    private static final String PREFS = "island-benefits";
    private static final String TOKEN = "installation-token";
    private static final String ACCESS_UNTIL = "access-until";
    private static final String LINK_UNTIL = "link-until";
    private final SharedPreferences preferences;

    static final class Failure extends IOException {
        final int status;
        Failure(int status) { super("Island benefit service: " + status); this.status = status; }
    }

    BenefitClient(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static final int DISPLAY_LIMIT = 8;

    static int floatingLimit(Context context) { return hasPremiumAccess(context) ? DISPLAY_LIMIT : 1; }

    static boolean hasPremiumAccess(Context context) {
        long expiry = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(ACCESS_UNTIL, 0);
        return expiry > System.currentTimeMillis();
    }

    long linkDeadline() { return preferences.getLong(LINK_UNTIL, 0); }
    void clearLink() { preferences.edit().remove(LINK_UNTIL).apply(); }

    JSONObject refresh() throws IOException, JSONException {
        if (!preferences.contains(TOKEN)) {
            JSONObject options = request("/api/public/benefits", "GET", null, null);
            if (!options.optBoolean("nosceAvailable") && !options.optBoolean("redeemAvailable")) return options;
        }
        return remember(call("/v1/benefits", "GET", null));
    }

    String startLogin() throws IOException, JSONException {
        JSONObject result = call("/v1/benefits/nosce/start", "POST", new JSONObject().put("label", "Android"));
        preferences.edit().putLong(LINK_UNTIL, (long) (result.getDouble("expiresAt") * 1000)).apply();
        return result.getString("url");
    }

    JSONObject finishLogin() throws IOException, JSONException {
        JSONObject result = remember(call("/v1/benefits/nosce/finish", "POST", null));
        clearLink();
        return result;
    }

    JSONObject redeem(String code) throws IOException, JSONException {
        return remember(call("/v1/benefits/redeem", "POST", new JSONObject().put("code", code).put("label", "Android")));
    }

    JSONObject remove(String account, String device) throws IOException, JSONException {
        return remember(call("/v1/benefits/" + account + "/devices/" + device, "DELETE", null));
    }

    private JSONObject remember(JSONObject result) {
        preferences.edit().putLong(ACCESS_UNTIL, (long) (result.optDouble("accessUntil", 0) * 1000)).apply();
        return result;
    }

    private JSONObject call(String path, String method, JSONObject body) throws IOException, JSONException {
        String token = preferences.getString(TOKEN, null);
        if (token == null) {
            token = request("/v1/installations", "POST", null, null).getString("token");
            preferences.edit().putString(TOKEN, token).apply();
        }
        try {
            return request(path, method, body, token);
        } catch (Failure error) {
            if (error.status == 401) preferences.edit().remove(TOKEN).remove(ACCESS_UNTIL).remove(LINK_UNTIL).apply();
            throw error;
        }
    }

    private static JSONObject request(String path, String method, JSONObject payload, String token)
            throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(ORIGIN + path).openConnection();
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
