package com.cooper.nosceisland;

import android.content.Context;
import android.content.res.Resources;
import android.os.LocaleList;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class IslandLanguage {
    static final String PREFERENCE = "island_language";
    static final String SYSTEM = "system";
    static final String[] CODES = {"en", "zh", "fr", "ko", "es"};
    static final String[] NAMES = {"English", "简体中文", "Français", "한국어", "Español"};
    private static JSONObject strings;

    private IslandLanguage() { }

    static String selected(Context context) {
        return DisplayOptions.settings(context).getString(PREFERENCE, SYSTEM);
    }

    private static boolean supports(String language) {
        for (String code : CODES) if (code.equals(language)) return true;
        return false;
    }

    static String code(Context context) {
        String selected = selected(context);
        if (supports(selected)) return selected;
        LocaleList languages = Resources.getSystem().getConfiguration().getLocales();
        for (int i = 0; i < languages.size(); i++) {
            String language = languages.get(i).getLanguage();
            if (supports(language)) return language;
        }
        return "en";
    }

    static Locale locale(Context context) {
        switch (code(context)) {
            case "zh": return Locale.SIMPLIFIED_CHINESE;
            case "fr": return Locale.FRANCE;
            case "ko": return Locale.KOREA;
            case "es": return Locale.forLanguageTag("es-ES");
            default: return Locale.US;
        }
    }

    static String text(Context context, String source) {
        String language = code(context);
        if ("zh".equals(language)) return source;
        JSONObject entry = catalog(context).optJSONObject(source);
        return entry == null ? source : entry.optString(language, entry.optString("en", source));
    }

    private static synchronized JSONObject catalog(Context context) {
        if (strings != null) return strings;
        try (InputStream stream = context.getResources().openRawResource(R.raw.island_strings);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int n; (n = stream.read(buffer)) >= 0;) bytes.write(buffer, 0, n);
            strings = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | org.json.JSONException error) {
            throw new IllegalStateException("Could not load Island translations", error);
        }
        return strings;
    }
}
