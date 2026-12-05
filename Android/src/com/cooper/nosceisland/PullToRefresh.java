package com.cooper.nosceisland;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;

final class PullToRefresh extends FrameLayout {
    private static final int REFRESH = View.generateViewId();
    private final ScrollView scroll;
    private final IslandUi ui;
    private final Runnable refresh;
    private final int slop;
    private final float threshold, restingOffset;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ring = new RectF();
    private final Runnable settle = () -> moveTo(0f);
    private ValueAnimator animator;
    private float downX, downY, offset;
    private int pointer = MotionEvent.INVALID_POINTER_ID;
    private boolean eligible, pulling, armed, refreshing, completed;
    private String actionLabel, refreshingLabel;

    PullToRefresh(Context context, ScrollView scroll, IslandUi ui, Runnable refresh) {
        super(context);
        this.scroll = scroll;
        this.ui = ui;
        this.refresh = refresh;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        threshold = ui.dp(59);
        restingOffset = ui.dp(48);
        addView(scroll, new LayoutParams(-1, -1));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void setLabels(String action, String progress) {
        actionLabel = action;
        refreshingLabel = progress;
    }

    void showPage(boolean busy) {
        removeCallbacks(settle);
        cancelAnimation();
        eligible = pulling = armed = completed = false;
        refreshing = busy;
        pointer = MotionEvent.INVALID_POINTER_ID;
        position(busy ? restingOffset : 0f);
    }

    void begin() {
        if (refreshing) return;
        removeCallbacks(settle);
        completed = false;
        refreshing = true;
        moveTo(restingOffset);
        announceForAccessibility(refreshingLabel);
        refresh.run();
    }

    void finish(boolean success) {
        if (!refreshing) return;
        refreshing = false;
        completed = success;
        invalidate();
        if (success && ValueAnimator.areAnimatorsEnabled()) postDelayed(settle, 240);
        else moveTo(0f);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                pointer = event.getPointerId(0);
                eligible = !refreshing && !scroll.canScrollVertically(-1);
                return false;
            case MotionEvent.ACTION_MOVE:
                return startPull(event);
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                eligible = false;
                pointer = MotionEvent.INVALID_POINTER_ID;
                return false;
            default:
                return false;
        }
    }

    private boolean startPull(MotionEvent event) {
        if (!eligible || refreshing) return false;
        int index = event.findPointerIndex(pointer);
        if (index < 0) return false;
        float dx = event.getX(index) - downX;
        float dy = event.getY(index) - downY;
        if (Math.abs(dx) > slop || Math.abs(dy) > slop) {
            eligible = false;
            if (dy > slop && dy > 1.25f * Math.abs(dx) && !scroll.canScrollVertically(-1)) {
                pulling = true;
                armed = completed = false;
                removeCallbacks(settle);
                cancelAnimation();
                follow(dy);
            }
        }
        return pulling;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return eligible;
            case MotionEvent.ACTION_MOVE:
                if (!pulling) return startPull(event);
                int index = event.findPointerIndex(pointer);
                if (index >= 0) follow(event.getY(index) - downY);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                boolean consumed = pulling;
                boolean commit = event.getActionMasked() == MotionEvent.ACTION_UP && armed;
                eligible = pulling = armed = false;
                pointer = MotionEvent.INVALID_POINTER_ID;
                if (commit) begin();
                else if (consumed) moveTo(0f);
                return consumed;
            default:
                return pulling;
        }
    }

    private void follow(float dy) {
        float distance = Math.max(0f, (dy - slop) * .55f);
        float stretch = Math.max(0f, distance - threshold);
        position(Math.min(distance, threshold) + threshold * .45f * stretch / (threshold + stretch));
        boolean reached = distance >= threshold;
        if (reached && !armed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        armed = reached;
    }

    private void position(float value) {
        offset = value;
        scroll.setTranslationY(value);
        invalidate();
    }

    private void moveTo(float end) {
        cancelAnimation();
        if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(offset - end) < 1f) {
            position(end);
            return;
        }
        animator = ValueAnimator.ofFloat(offset, end);
        animator.setDuration(190);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(animation -> position((float) animation.getAnimatedValue()));
        animator.start();
    }

    private void cancelAnimation() {
        if (animator != null) animator.cancel();
        animator = null;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (offset < 1f) return;
        float centerX = getWidth() / 2f;
        float centerY = offset / 2f;
        float radius = ui.dp(15);
        int alpha = Math.min(255, Math.round(255 * offset / restingOffset));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ui.tint);
        paint.setAlpha(alpha);
        canvas.save();
        canvas.clipRect(0, 0, getWidth(), offset);
        canvas.drawCircle(centerX, centerY, radius, paint);
        paint.setColor(ui.accent);
        paint.setAlpha(alpha);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        float mark = ui.dp(6);
        if (completed) {
            canvas.drawLine(centerX - mark, centerY, centerX - mark / 4f, centerY + mark * .7f, paint);
            canvas.drawLine(centerX - mark / 4f, centerY + mark * .7f, centerX + mark, centerY - mark * .7f, paint);
        } else {
            ring.set(centerX - mark, centerY - mark, centerX + mark, centerY + mark);
            boolean rotating = refreshing && ValueAnimator.areAnimatorsEnabled();
            float start = rotating ? SystemClock.uptimeMillis() % 900L * .4f - 90f : -90f;
            float sweep = refreshing ? 248f : 65f + 267f * Math.min(1f, offset / threshold);
            canvas.drawArc(ring, start, sweep, false, paint);
            if (rotating) postInvalidateOnAnimation();
        }
        canvas.restore();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (!refreshing && actionLabel != null) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REFRESH, actionLabel));
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == REFRESH && !refreshing) {
            begin();
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(settle);
        cancelAnimation();
        super.onDetachedFromWindow();
    }
}
