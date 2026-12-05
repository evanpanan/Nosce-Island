package com.cooper.nosceisland;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.LinearLayout;

final class FrostedTabBar extends LinearLayout {
    private final IslandUi ui;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private final RectF drop = new RectF();
    private Shader glass, sheen, rim;
    private int selected;
    private boolean pressed;
    private float center, stretch;
    private ValueAnimator slide;

    FrostedTabBar(Context context, IslandUi ui) {
        super(context);
        this.ui = ui;
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(ui.dp(3), ui.dp(4), ui.dp(3), ui.dp(4));
        setElevation(ui.dp(3));
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                if (view.getWidth() <= 0 || view.getHeight() <= 0) return;
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f);
            }
        });
        setWillNotDraw(false);
    }

    void select(int index) {
        if (selected == index) return;
        selected = index;
        if (getWidth() == 0) return;
        if (slide != null) slide.cancel();
        float destination = targetCenter();
        if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(center - destination) < 1f) {
            center = destination;
            stretch = 0;
            invalidate();
            return;
        }
        slide = ValueAnimator.ofFloat(center, destination);
        slide.setDuration(320);
        slide.setInterpolator(new OvershootInterpolator(.85f));
        slide.addUpdateListener(frame -> {
            center = (float) frame.getAnimatedValue();
            stretch = (float) Math.sin(Math.PI * frame.getCurrentPlayTime() / frame.getDuration());
            invalidate();
        });
        slide.start();
    }

    private float targetCenter() {
        View child = getChildAt(selected);
        return child == null ? getWidth() / 2f : (child.getLeft() + child.getRight()) / 2f;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed || slide == null || !slide.isRunning()) {
            if (slide != null) slide.cancel();
            center = targetCenter();
            stretch = 0;
        }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (height == 0) return;
        glass = gradient(height, ui.dark ? 0xff2e483d : 0xffe8f4ea, ui.dark ? 0xff182822 : 0xffd8e8dc);
        sheen = new LinearGradient(0, 0, 0, height,
                ui.dark ? new int[]{0xff8ab9a4, 0xff557f6b, 0xff426a58, 0xff3f6a55}
                        : new int[]{0xfff9fff9, 0xffd3e9d9, 0xffa2cbb0, 0xffc3e2cd},
                new float[]{0f, .23f, .72f, 1f}, Shader.TileMode.CLAMP);
        rim = gradient(height, ui.dark ? 0xff9cc8b4 : 0xfffbfffa, ui.dark ? 0xff416956 : 0xff99bda4);
    }

    private Shader gradient(int height, int top, int bottom) {
        return new LinearGradient(0, 0, 0, height, top, bottom, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (glass == null) return;
        float height = getHeight();
        float edge = Math.max(1f, ui.dp(1) / 2f);
        track.set(edge, edge, getWidth() - edge, height - edge);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(glass);
        canvas.drawRoundRect(track, height / 2f, height / 2f, paint);
        paint.setShader(null);
        paint.setColor(ui.dark ? 0xff507765 : 0xffa7c5af);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(edge * 2f);
        canvas.drawRoundRect(track, height / 2f, height / 2f, paint);

        View item = getChildAt(selected);
        if (item == null || item.getWidth() == 0) return;
        boolean squeeze = pressed && ValueAnimator.areAnimatorsEnabled();
        float halfWidth = item.getWidth() * (.50f + .11f * stretch + (squeeze ? .035f : 0f));
        float vertical = ui.dp(5) + ui.dp(2) * stretch + (squeeze ? ui.dp(2) : 0f);
        float x = Math.max(halfWidth + ui.dp(4), Math.min(getWidth() - halfWidth - ui.dp(4), center));
        drop.set(x - halfWidth, vertical, x + halfWidth, height - vertical);
        float rounding = drop.height() / 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(sheen);
        canvas.drawRoundRect(drop, rounding, rounding, paint);
        paint.setShader(rim);
        paint.setStrokeWidth(edge * 1.4f);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(drop, rounding, rounding, paint);
        paint.setShader(null);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                invalidate();
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onDetachedFromWindow() {
        if (slide != null) slide.cancel();
        super.onDetachedFromWindow();
    }
}
