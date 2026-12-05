package com.cooper.nosceisland;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

final class DisplayOptions {
    static final String APPEARANCE = "appearance";
    static final String RED_UP = "red_up";
    static final String LOCKED = "locked";
    static final String OPACITY = "opacity";
    static final String OVERLAY_STYLE = "overlay_style";
    private static final String OVERLAY_ENABLED = "overlay_enabled";
    static final String RAIL_X = "rail_x";
    static final String RAIL_Y = "rail_y";
    static final String CAPSULE_X = "capsule_x";
    static final String CAPSULE_Y = "capsule_y";

    enum OverlayStyle {
        RAIL("侧边窄条"), CAPSULE("顶部行情胶囊");

        final String label;

        OverlayStyle(String label) { this.label = label; }
    }

    private DisplayOptions() { }

    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("display", Context.MODE_PRIVATE);
    }

    static OverlayStyle overlayStyle(Context context) {
        String value = settings(context).getString(OVERLAY_STYLE, OverlayStyle.RAIL.name());
        return OverlayStyle.CAPSULE.name().equals(value) ? OverlayStyle.CAPSULE : OverlayStyle.RAIL;
    }

    static OverlayStyle overlayStyle(Context context, int assetCount) {
        return assetCount > 1 ? OverlayStyle.RAIL : overlayStyle(context);
    }

    static boolean overlayEnabled(Context context) {
        return settings(context).getBoolean(OVERLAY_ENABLED, false);
    }

    static void setOverlayEnabled(Context context, boolean enabled) {
        settings(context).edit().putBoolean(OVERLAY_ENABLED, enabled).apply();
    }

    static String appearance(Context context) {
        return settings(context).getString(APPEARANCE, "dark");
    }

    static boolean dark(Context context) {
        String mode = appearance(context);
        if ("dark".equals(mode)) return true;
        if ("light".equals(mode)) return false;
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static int opacity(Context context) {
        return Math.max(40, Math.min(100, settings(context).getInt(OPACITY, 95)));
    }

    static int quoteColor(Context context, MarketData.Quote quote, boolean dark, int neutral) {
        return changeColor(context, quote == null ? null : quote.change, dark, neutral);
    }

    static int changeColor(Context context, Double change, boolean dark, int neutral) {
        if (change == null || change == 0) return neutral;
        boolean upIsRed = settings(context).getBoolean(RED_UP, false);
        boolean red = upIsRed == (change > 0);
        if (red) return dark ? 0xfff3aaa9 : 0xffa9504f;
        return dark ? 0xffade2c8 : 0xff20674f;
    }
}
