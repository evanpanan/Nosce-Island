package com.cooper.nosceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One fixed-size summary, updated in place independently of scrolling quote rows. */
final class MarketBreadthHeader extends LinearLayout {
    private final IslandUi ui;
    private final TextView total, up, down;
    private final Path waveform = new Path();
    private final Path contours = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int saved = -1, rising = -1, falling = -1;

    MarketBreadthHeader(Context context, IslandUi ui) {
        super(context);
        this.ui = ui;
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(ui.dp(45), ui.dp(13), ui.dp(15), ui.dp(28));
        setMinimumHeight(ui.dp(62));
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff0c292e, 0xff0c4b46});
        background.setCornerRadius(ui.dp(15));
        setBackground(background);
        setClipToOutline(true);
        setWillNotDraw(false);

        total = ui.numeric("", 14, Color.WHITE, true);
        total.setMaxLines(1);
        total.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        total.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        addView(total, new LayoutParams(0, -2, 1));
        addView(ui.text("24h", 12, 0xffc3d8dc, true));
        up = count();
        down = count();
    }

    private TextView count() {
        TextView label = ui.numeric("", 13, Color.WHITE, true);
        label.setPadding(ui.dp(10), 0, 0, 0);
        addView(label);
        return label;
    }

    void show(int size, int advances, int declines) {
        int positive = DisplayOptions.changeColor(getContext(), 1d, true, Color.WHITE);
        int negative = DisplayOptions.changeColor(getContext(), -1d, true, Color.WHITE);
        if (size == saved && advances == rising && declines == falling && up.getCurrentTextColor() == positive) return;
        saved = size;
        rising = advances;
        falling = declines;
        total.setText(IslandLanguage.text(getContext(), "我的自选  ") + size);
        up.setText("↗︎ " + advances);
        down.setText("↘︎ " + declines);
        up.setTextColor(positive);
        down.setTextColor(negative);
        up.setContentDescription(IslandLanguage.text(getContext(), "上涨") + " " + advances);
        down.setContentDescription(IslandLanguage.text(getContext(), "下跌") + " " + declines);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        super.onSizeChanged(w, h, oldWidth, oldHeight);
        float x = ui.dp(15), y = (h - getPaddingBottom() + getPaddingTop()) / 2f;
        waveform.reset();
        waveform.moveTo(x, y);
        waveform.lineTo(x + ui.dp(5), y);
        waveform.lineTo(x + ui.dp(9), y - ui.dp(8));
        waveform.lineTo(x + ui.dp(13), y + ui.dp(8));
        waveform.lineTo(x + ui.dp(17), y - ui.dp(4));
        waveform.lineTo(x + ui.dp(19), y);
        waveform.lineTo(x + ui.dp(20), y);
        contours.reset();
        for (int i = 0; i < 12; i++) {
            float top = ui.dp(5 * i);
            contours.moveTo(w - ui.dp(155), top + ui.dp(28));
            contours.cubicTo(w - ui.dp(101), top - ui.dp(52), w - ui.dp(63), top + ui.dp(65),
                    w, top - ui.dp(18));
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.8f * getResources().getDisplayMetrics().density);
        paint.setColor(0x0effffff);
        canvas.drawPath(contours, paint);
        paint.setStrokeWidth(ui.dp(2));
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xff52e0b1);
        canvas.drawPath(waveform, paint);

        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(ui.dp(38), (getHeight() - getPaddingBottom() + getPaddingTop()) / 2f,
                1.7f * getResources().getDisplayMetrics().density, paint);
        float inset = ui.dp(15);
        float end = getWidth() - inset;
        float gap = rising > 0 && falling > 0 ? ui.dp(3) : 0;
        int moving = rising + falling;
        if (moving <= 0) {
            segment(canvas, inset, end, 0x30ffffff);
            return;
        }
        float split = inset + (end - inset - gap) * rising / moving;
        if (rising > 0) segment(canvas, inset, split, up.getCurrentTextColor());
        if (falling > 0) segment(canvas, split + gap, end, down.getCurrentTextColor());
    }

    private void segment(Canvas canvas, float left, float right, int color) {
        float bottom = getHeight() - ui.dp(14);
        paint.setColor(color);
        canvas.drawRoundRect(left, bottom - ui.dp(5), right, bottom, ui.dp(3), ui.dp(3), paint);
    }
}
