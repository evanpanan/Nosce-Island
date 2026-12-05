package com.cooper.nosceisland;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

final class UpdateSwipeControl extends View {
    private final IslandUi ui;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable confirmed;
    private final float thumb;
    private final float inset;
    private float startX;
    private float offset;
    private boolean tracking;

    UpdateSwipeControl(Context context, IslandUi ui, Runnable confirmed) {
        super(context);
        this.ui = ui;
        this.confirmed = confirmed;
        thumb = ui.dp(20);
        inset = ui.dp(5);
        setContentDescription(IslandLanguage.text(getContext(), "滑动更新"));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setFocusable(true);
    }

    private float travel() {
        return Math.max(1f, getWidth() - 2f * (inset + thumb));
    }

    @Override protected void onDraw(Canvas canvas) {
        float middle = getHeight() / 2f;
        paint.setColor(ui.tint);
        canvas.drawRoundRect(0, 0, getWidth(), getHeight(), middle, middle, paint);
        paint.setColor(hasFocus() ? ui.accent : ui.border);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(ui.dp(1));
        canvas.drawRoundRect(1, 1, getWidth() - 1, getHeight() - 1, middle, middle, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ui.ink);
        paint.setAlpha((int) (255 * (1 - offset / travel())));
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(ui.dp(15));
        String label = IslandLanguage.text(getContext(), "滑动更新");
        float labelWidth = paint.measureText(label);
        float available = getWidth() - 2 * thumb - ui.dp(22);
        if (available > 0 && labelWidth > available) paint.setTextSize(ui.dp(15) * available / labelWidth);
        canvas.drawText(label, (getWidth() + 2 * thumb + 2 * inset) / 2f,
                middle - (paint.ascent() + paint.descent()) / 2, paint);

        float center = thumb + inset + offset;
        paint.setColor(ui.accent);
        canvas.drawCircle(center, middle, thumb, paint);
        paint.setColor(ui.dark ? 0xff153229 : 0xffffffff);
        paint.setStrokeWidth(ui.dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        float arrow = ui.dp(6);
        canvas.drawLine(center - arrow, middle, center + arrow, middle, paint);
        canvas.drawLine(center + arrow, middle, center, middle - arrow, paint);
        canvas.drawLine(center + arrow, middle, center, middle + arrow, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (event.getX() > 2 * thumb + 2 * inset) return false;
                tracking = true;
                startX = event.getX();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!tracking) return false;
                offset = Math.max(0f, Math.min(travel(), event.getX() - startX));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!tracking) return false;
                boolean done = event.getActionMasked() == MotionEvent.ACTION_UP
                        && event.getX() - startX >= .86f * travel();
                tracking = false;
                offset = 0f;
                invalidate();
                if (done) performClick();
                return true;
            default:
                return tracking;
        }
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Button");
        info.setClickable(true);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, IslandLanguage.text(getContext(), "开始更新")));
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle args) {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) return performClick();
        return super.performAccessibilityAction(action, args);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_SPACE) {
            return performClick();
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override public boolean performClick() {
        super.performClick();
        confirmed.run();
        return true;
    }
}
