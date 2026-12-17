package com.cooper.nosceisland;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class IslandUi {
    enum TabIcon { WATCHLIST, MARKET, SETTINGS }
    private final Context context;
    final boolean dark;
    final int paper, surface, ink, secondary, border, tint, accent;
    final int tabInk, tabMuted;

    IslandUi(Context context) {
        this(context, DisplayOptions.dark(context));
    }

    IslandUi(Context context, boolean dark) {
        this.context = context;
        this.dark = dark;
        paper = dark ? 0xff0c141a : 0xfff3f7f7;
        surface = dark ? 0xff142128 : Color.WHITE;
        ink = dark ? 0xfff1f8f8 : 0xff10272c;
        secondary = dark ? 0xff9fb4bb : 0xff536b72;
        border = dark ? 0xff273940 : 0xffdce6e8;
        tint = dark ? 0xff193c39 : 0xffddf5ec;
        accent = dark ? 0xff52e0b1 : 0xff007960;
        tabInk = accent;
        tabMuted = secondary;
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
        int ripple = dark ? 0x2652e0b1 : 0x20007960;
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

    TextView bold(String value, int size, int color) {
        TextView label = text(value, size, color, false);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLetterSpacing(-.018f);
        return label;
    }

    TextView numeric(String value, int size, int color, boolean strong) {
        TextView label = strong ? bold(value, size, color) : text(value, size, color, false);
        label.setFontFeatureSettings("tnum");
        return label;
    }

    GradientDrawable chip(int color) {
        // Keep the small rose percentage legible on a white surface.
        return background((color & 0x00ffffff) | (dark ? 0x1f000000 : 0x16000000), 7, Color.TRANSPARENT);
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

    View coin(MarketData.Asset asset, int size) {
        String symbol = asset.symbol;
        boolean stock = StockFeed.isStock(asset.id);
        Bitmap issuer = stock ? MarketAssetLogos.issuer(context, asset.id) : null;
        boolean hasVector = !stock || symbol.matches("AAPL|AMZN|GOOG|GOOGL|META|MSFT|NVDA|TSLA");
        int logo = issuer == null && hasVector ? logoResource(symbol) : 0;
        Bitmap bitmap = issuer;
        if (bitmap == null && logo == 0) bitmap = MarketAssetLogos.icon(context, asset.id);
        if (stock && logo == 0 && bitmap == null && YahooEquities.supports(asset.id)) {
            StockLogo icon = new StockLogo(context, asset);
            icon.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
            return icon;
        }
        View badge;
        if (logo != 0 || bitmap != null) {
            ImageView image = new ImageView(context);
            if (logo != 0) image.setImageResource(logo);
            else {
                image.setImageBitmap(bitmap);
                if (issuer != null) {
                    int inset = Math.round(dp(size) * .07f);
                    image.setPadding(inset, inset, inset, inset);
                }
                image.setBackground(background(Color.WHITE, size, Color.TRANSPARENT));
            }
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            image.setClipToOutline(true);
            badge = image;
        } else {
            String initials = symbol.substring(0, Math.min(symbol.length(), 2));
            TextView fallback = text(initials, size <= 36 ? 13 : 16, Color.WHITE, true);
            fallback.setGravity(Gravity.CENTER);
            fallback.setBackground(background(0xff37725d, size, Color.TRANSPARENT));
            badge = fallback;
        }
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        badge.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return badge;
    }

    private int logoResource(String symbol) {
        switch (symbol) {
            case "AAPL": return R.drawable.asset_aapl;
            case "ADA": return R.drawable.asset_ada;
            case "AMZN": return R.drawable.asset_amzn;
            case "AVAX": return R.drawable.asset_avax;
            case "BNB": return R.drawable.asset_bnb;
            case "BTC": return R.drawable.asset_btc;
            case "DOGE": return R.drawable.asset_doge;
            case "ETH": return R.drawable.asset_eth;
            case "GOOG":
            case "GOOGL": return R.drawable.asset_googl;
            case "LINK": return R.drawable.asset_link;
            case "META": return R.drawable.asset_meta;
            case "MSFT": return R.drawable.asset_msft;
            case "NVDA": return R.drawable.asset_nvda;
            case "SOL": return R.drawable.asset_sol;
            case "TSLA": return R.drawable.asset_tsla;
            case "USDC": return R.drawable.asset_usdc;
            case "USDT": return R.drawable.asset_usdt;
            case "XRP": return R.drawable.asset_xrp;
            default: return 0;
        }
    }

    View tabIcon(TabIcon icon) {
        View image = new View(context) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();

            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                canvas.save();
                canvas.scale(getWidth() / 24f, getHeight() / 24f);
                paint.setColor(isSelected() ? tabInk : tabMuted);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(isSelected() ? 2.1f : 1.7f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                if (icon == TabIcon.WATCHLIST) {
                    if (isSelected()) paint.setStyle(Paint.Style.FILL);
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
