package com.cooper.nosceisland;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

final class IslandUi {
    enum TabIcon { WATCHLIST, MARKET, SETTINGS }
    private final Context context;
    final boolean dark;
    final int paper, surface, ink, secondary, border, tint, accent;

    IslandUi(Context context) {
        this.context = context;
        dark = DisplayOptions.dark(context);
        paper = dark ? 0xff090a09 : 0xfff3f4f1;
        surface = dark ? 0xff1c1d1d : 0xfffdfdfa;
        ink = dark ? 0xffeef7ee : 0xff153229;
        secondary = dark ? 0xffa8b5ac : 0xff51655a;
        border = dark ? 0xff2b332e : 0xffdce5dc;
        tint = dark ? 0xff323e37 : 0xffdfede0;
        accent = dark ? 0xff9ce6c7 : 0xff246047;
    }

    int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    GradientDrawable background(int fill, int radius, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) background.setStroke(dp(1), stroke);
        return background;
    }

    RippleDrawable interactive(int fill, int radius, int stroke) {
        int ripple = dark ? 0x31c3edce : 0x20226546;
        return new RippleDrawable(ColorStateList.valueOf(ripple), background(fill, radius, stroke),
                background(Color.WHITE, radius, Color.TRANSPARENT));
    }

    LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    void add(LinearLayout parent, View child, int topGap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topGap);
        parent.addView(child, params);
    }

    TextView text(String value, int size, int color, boolean strong) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (strong) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    TextView button(String value, int size, Runnable action) {
        TextView button = text(value, size, ink, true);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(dp(44));
        button.setMinHeight(dp(44));
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setBackground(interactive(tint, 14, Color.TRANSPARENT));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    TextView coin(String symbol, int size) {
        String value;
        int fill;
        switch (symbol) {
            case "BTC": value = "₿"; fill = 0xffab520b; break;
            case "ETH": value = "◆"; fill = 0xff535fba; break;
            case "SOL": value = "≋"; fill = 0xff4e3a79; break;
            default: value = symbol.substring(0, Math.min(symbol.length(), 2)); fill = 0xff37725d;
        }
        TextView coin = text(value, size <= 36 ? 13 : 16, Color.WHITE, true);
        coin.setGravity(Gravity.CENTER);
        coin.setBackground(background(fill, size, Color.TRANSPARENT));
        coin.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        coin.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return coin;
    }

    View tabIcon(TabIcon icon) {
        View image = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                canvas.save();
                canvas.scale(getWidth() / 24f, getHeight() / 24f);
                paint.setColor(accent);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.65f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                if (icon == TabIcon.WATCHLIST) {
                    path.reset();
                    path.moveTo(12, 3); path.lineTo(14.8f, 8.7f);
                    path.lineTo(21, 9.6f); path.lineTo(16.5f, 14);
                    path.lineTo(17.6f, 20.3f); path.lineTo(12, 17.3f);
                    path.lineTo(6.4f, 20.3f); path.lineTo(7.5f, 14);
                    path.lineTo(3, 9.6f); path.lineTo(9.2f, 8.7f);
                    path.close();
                    canvas.drawPath(path, paint);
                } else if (icon == TabIcon.MARKET) {
                    canvas.drawLine(4, 20, 20, 20, paint);
                    canvas.drawLine(7, 16, 7, 11, paint);
                    canvas.drawLine(12, 16, 12, 5, paint);
                    canvas.drawLine(17, 16, 17, 8, paint);
                } else {
                    for (int row = 0; row < 3; row++) {
                        float y = 6 + row * 6;
                        float x = row == 1 ? 16 : 9;
                        canvas.drawLine(4, y, x - 2.4f, y, paint);
                        canvas.drawLine(x + 2.4f, y, 20, y, paint);
                        canvas.drawCircle(x, y, 2.2f, paint);
                    }
                }
                canvas.restore();
            }
        };
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }
}
