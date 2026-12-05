package com.cooper.nosceisland;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

final class FrostedTabBar extends LinearLayout {
    private final IslandUi ui;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private final RectF drop = new RectF();
    private final int slop;
    private Shader glass, sheen, rim;
    private Shader liftedSheen, liftedRim, innerHighlight;
    private int selected;
    private int pointer = MotionEvent.INVALID_POINTER_ID;
    private float downX, downY, center;
    private boolean pressed, dragging, rejected;
    private ValueAnimator slide;

    FrostedTabBar(Context context, IslandUi ui) {
        super(context);
        this.ui = ui;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(ui.dp(3), ui.dp(4), ui.dp(3), ui.dp(4));
        setElevation(ui.dp(3));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                if (view.getWidth() <= 0 || view.getHeight() <= 0) return;
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f);
            }
        });
        setWillNotDraw(false);
    }

    RippleDrawable itemBackground() {
        if (ui.dark) return ui.interactive(Color.TRANSPARENT, 24, Color.TRANSPARENT);
        return new RippleDrawable(ColorStateList.valueOf(0x17000000), null,
                ui.background(Color.WHITE, 24, Color.TRANSPARENT));
    }

    void select(int index) {
        if (selected == index) return;
        selected = index;
        if (getWidth() > 0) settle();
    }

    private void settle() {
        cancelSlide();
        float target = tabCenter(selected);
        if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(center - target) < 1f) {
            center = target;
            invalidate();
            return;
        }
        slide = ValueAnimator.ofFloat(center, target);
        slide.setDuration(155);
        slide.setInterpolator(new DecelerateInterpolator());
        slide.addUpdateListener(frame -> {
            center = (float) frame.getAnimatedValue();
            invalidate();
        });
        slide.start();
    }

    private void cancelSlide() {
        if (slide != null) slide.cancel();
        slide = null;
    }

    private float tabCenter(int index) {
        View item = getChildAt(index);
        return item == null ? getWidth() / 2f : (item.getLeft() + item.getRight()) / 2f;
    }

    private int closestTab(float x) {
        int nearest = selected;
        float distance = Math.abs(x - tabCenter(nearest));
        for (int i = 0; i < getChildCount(); i++) {
            float candidate = Math.abs(x - tabCenter(i));
            if (candidate < distance) {
                distance = candidate;
                nearest = i;
            }
        }
        return nearest;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!dragging && (changed || slide == null || !slide.isRunning())) {
            cancelSlide();
            center = tabCenter(selected);
        }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (height == 0) return;
        glass = gradient(height, ui.dark ? 0xff2e483d : 0xfbffffff, ui.dark ? 0xff182822 : 0xf5f5f5f5);
        sheen = new LinearGradient(0, 0, 0, height,
                ui.dark ? new int[]{0xff8ab9a4, 0xff557f6b, 0xff426a58, 0xff3f6a55}
                        : new int[]{0xffffffff, 0xfff5f5f5, 0xffdfdfdf, 0xffd6d6d6},
                new float[]{0f, .23f, .72f, 1f}, Shader.TileMode.CLAMP);
        rim = gradient(height, ui.dark ? 0xff9cc8b4 : 0xffb5b5b5, ui.dark ? 0xff416956 : 0xffa1a1a1);
        if (!ui.dark) {
            liftedSheen = new LinearGradient(0, 0, 0, height,
                    new int[]{0xffffffff, 0xfff8f8f8, 0xffd2d2d2, 0xffc3c3c3},
                    new float[]{0f, .23f, .72f, 1f}, Shader.TileMode.CLAMP);
            liftedRim = gradient(height, 0xffa4a4a4, 0xff898989);
            innerHighlight = new LinearGradient(0, 0, 0, height,
                    new int[]{0xffffffff, 0xffffffff, 0x00ffffff},
                    new float[]{0f, .27f, .64f}, Shader.TileMode.CLAMP);
        }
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
        paint.setColor(ui.dark ? 0xff507765 : 0xffe0e0e0);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(edge * 2f);
        canvas.drawRoundRect(track, height / 2f, height / 2f, paint);

        View item = getChildAt(selected);
        if (item == null || item.getWidth() == 0) return;
        boolean squeeze = pressed && ValueAnimator.areAnimatorsEnabled();
        float halfWidth = item.getWidth() * (squeeze ? .52f : .50f);
        float vertical = ui.dp(squeeze ? 7 : 5);
        float x = Math.max(halfWidth + ui.dp(4), Math.min(getWidth() - halfWidth - ui.dp(4), center));
        drop.set(x - halfWidth, vertical, x + halfWidth, height - vertical);
        float rounding = drop.height() / 2f;
        boolean lifted = !ui.dark && dragging;
        paint.setStyle(Paint.Style.FILL);
        if (!ui.dark) drawDropShadow(canvas, rounding, lifted);
        paint.setAlpha(255);
        paint.setShader(lifted ? liftedSheen : sheen);
        canvas.drawRoundRect(drop, rounding, rounding, paint);
        paint.setShader(lifted ? liftedRim : rim);
        paint.setStrokeWidth(edge * (lifted ? 2f : 1.4f));
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(drop, rounding, rounding, paint);
        if (!ui.dark) {
            float lip = ui.dp(1);
            paint.setShader(innerHighlight);
            paint.setStrokeWidth(lip);
            canvas.drawRoundRect(drop.left + lip, drop.top + lip, drop.right - lip, drop.bottom - lip,
                    rounding - lip, rounding - lip, paint);
        }
        paint.setShader(null);
    }

    private void drawDropShadow(Canvas canvas, float rounding, boolean lifted) {
        float spill = ui.dp(lifted ? 2 : 1);
        float offset = ui.dp(lifted ? 3 : 2);
        paint.setColor(lifted ? 0x12000000 : 0x0c000000);
        canvas.drawRoundRect(drop.left - spill, drop.top + offset - spill,
                drop.right + spill, drop.bottom + offset + spill,
                rounding + spill, rounding + spill, paint);
        paint.setColor(lifted ? 0x24000000 : 0x17000000);
        canvas.drawRoundRect(drop.left, drop.top + offset, drop.right, drop.bottom + offset,
                rounding, rounding, paint);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointer = event.getPointerId(0);
            downX = event.getX();
            downY = event.getY();
            pressed = true;
            dragging = rejected = false;
            invalidate();
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pointer = MotionEvent.INVALID_POINTER_ID;
            pressed = false;
            invalidate();
        }
        return handled;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                return follow(event);
            case MotionEvent.ACTION_POINTER_DOWN:
                rejected = true;
                return true;
            default:
                return false;
        }
    }

    private boolean follow(MotionEvent event) {
        if (rejected) return true;
        int index = event.findPointerIndex(pointer);
        if (index < 0) return false;
        float x = event.getX(index);
        if (!dragging) {
            float dx = Math.abs(x - downX);
            float dy = Math.abs(event.getY(index) - downY);
            if (dy > slop && dy > dx) {
                rejected = true;
                pressed = false;
                invalidate();
                return true;
            }
            if (dx <= slop || dx <= dy) return false;
            dragging = true;
            cancelSlide();
        }
        float first = tabCenter(0), last = tabCenter(getChildCount() - 1);
        center = Math.max(Math.min(first, last), Math.min(Math.max(first, last), x));
        invalidate();
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return true;
            case MotionEvent.ACTION_MOVE:
                follow(event);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                rejected = true;
                finishDrag(-1);
                return true;
            case MotionEvent.ACTION_UP:
                int index = event.findPointerIndex(pointer);
                boolean inside = index >= 0 && event.getY(index) >= -ui.dp(12)
                        && event.getY(index) <= getHeight() + ui.dp(12);
                finishDrag(inside && !rejected ? closestTab(event.getX(index)) : -1);
                return true;
            case MotionEvent.ACTION_CANCEL:
                finishDrag(-1);
                return true;
            default:
                return true;
        }
    }

    private void finishDrag(int target) {
        if (!dragging) return;
        dragging = false;
        if (target >= 0 && target != selected) {
            getChildAt(target).performClick();
        } else {
            settle();
        }
    }

    @Override protected void onDetachedFromWindow() {
        cancelSlide();
        super.onDetachedFromWindow();
    }
}
