package com.cooper.nosceisland;

import android.animation.ValueAnimator;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class WatchlistGestures {
    private static final int MOVE_UP = View.generateViewId();
    private static final int MOVE_DOWN = View.generateViewId();
    private static final int FLOAT = View.generateViewId();
    private static final int REMOVE = View.generateViewId();
    private final ViewGroup rows;
    private final ScrollView viewport;
    private final IslandUi ui;
    private final int slop;
    private final int scrollEdge;
    private final int scrollStep;
    private final BiConsumer<String, String> move;
    private final Consumer<String> remove, toggleFloating;
    private final Runnable finished;
    private final Runnable autoScroll = this::advanceScroll;
    private Row selected;
    private Row target;
    private float pointerY;
    private float selectedAtY;
    private int selectedAtScroll;
    private boolean touching;

    WatchlistGestures(ViewGroup rows, ScrollView viewport, IslandUi ui,
            BiConsumer<String, String> move, Consumer<String> remove, Consumer<String> toggleFloating, Runnable finished) {
        this.rows = rows;
        this.viewport = viewport;
        this.ui = ui;
        scrollEdge = ui.dp(44);
        scrollStep = ui.dp(8);
        this.move = move;
        this.remove = remove;
        this.toggleFloating = toggleFloating;
        this.finished = finished;
        slop = ViewConfiguration.get(rows.getContext()).getScaledTouchSlop();
    }

    boolean interacting() { return touching || selected != null; }
    boolean dragging() { return selected != null; }

    void attach(View wrapper, View card, View delete, android.widget.TextView floating, View badge, String id) {
        Row row = new Row(id, wrapper, card, delete, card.getBackground());
        wrapper.setTag(row);
        Gesture gesture = new Gesture(row, floating, badge);
        card.setOnTouchListener(gesture);
        card.setOnLongClickListener(view -> gesture.select());
        card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                if (adjacent(row, -1) != null) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(MOVE_UP, IslandLanguage.text(rows.getContext(), "向上移动")));
                if (adjacent(row, 1) != null) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(MOVE_DOWN, IslandLanguage.text(rows.getContext(), "向下移动")));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(FLOAT, floating.getText()));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE, IslandLanguage.text(rows.getContext(), "删除")));
            }

            @Override public boolean performAccessibilityAction(View view, int action, Bundle args) {
                if (action == FLOAT) { toggleFloating.accept(id); return true; }
                if (action == REMOVE) {
                    remove.accept(id);
                    return true;
                }
                if (action == MOVE_UP || action == MOVE_DOWN) {
                    Row next = adjacent(row, action == MOVE_UP ? -1 : 1);
                    if (next != null) {
                        move.accept(id, next.id);
                        return true;
                    }
                }
                return super.performAccessibilityAction(view, action, args);
            }
        });
    }

    void close() {
        if (selected != null) finishDrag(false);
    }

    private Row rowAt(int index) {
        if (index < 0 || index >= rows.getChildCount()) return null;
        Object tag = rows.getChildAt(index).getTag();
        return tag instanceof Row ? (Row) tag : null;
    }

    private Row adjacent(Row row, int offset) {
        return rowAt(rows.indexOfChild(row.wrapper) + offset);
    }

    private void updateDrag() {
        Row row = selected;
        float dy = pointerY - selectedAtY + viewport.getScrollY() - selectedAtScroll;
        if (Math.abs(dy) < slop) dy = 0;
        row.wrapper.setTranslationY(dy);
        float center = center(row) + dy;
        int source = rows.indexOfChild(row.wrapper);
        int to = source;
        if (dy < 0) {
            while (to > 0 && center < center(rowAt(to - 1))) to--;
        } else if (dy > 0) {
            while (to < rows.getChildCount() - 1 && center > center(rowAt(to + 1))) to++;
        }
        target = rowAt(to);
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) row.wrapper.getLayoutParams();
        int extent = row.wrapper.getHeight() + lp.topMargin + lp.bottomMargin;
        for (int i = 0; i < rows.getChildCount(); i++) {
            if (i == source) continue;
            int translation = i > source && i <= to ? -extent : i >= to && i < source ? extent : 0;
            Row neighbor = rowAt(i);
            if (neighbor.targetOffset == translation) continue;
            neighbor.targetOffset = translation;
            neighbor.wrapper.animate().cancel();
            if (ValueAnimator.areAnimatorsEnabled()) {
                neighbor.wrapper.animate().translationY(translation).setDuration(155).start();
            } else {
                neighbor.wrapper.setTranslationY(translation);
            }
        }
    }

    private int center(Row row) { return row.wrapper.getTop() + row.wrapper.getHeight() / 2; }

    private int scrollDirection() {
        int[] location = new int[2];
        viewport.getLocationOnScreen(location);
        float relativeY = pointerY - location[1];
        if (relativeY < scrollEdge) return -1;
        return relativeY > viewport.getHeight() - scrollEdge ? 1 : 0;
    }

    private void scheduleScroll() {
        viewport.removeCallbacks(autoScroll);
        int direction = scrollDirection();
        if (direction != 0 && viewport.canScrollVertically(direction)) viewport.postOnAnimation(autoScroll);
    }

    private void advanceScroll() {
        if (selected == null) return;
        int direction = scrollDirection();
        if (direction == 0 || !viewport.canScrollVertically(direction)) return;
        viewport.scrollBy(0, direction * scrollStep);
        updateDrag();
        scheduleScroll();
    }

    private void finishDrag(boolean commit) {
        Row source = selected;
        Row destination = target;
        selected = null;
        target = null;
        touching = false;
        viewport.removeCallbacks(autoScroll);
        source.card.setBackground(source.background);
        source.card.setSelected(false);
        source.wrapper.setTranslationZ(0f);
        for (int i = 0; i < rows.getChildCount(); i++) {
            Row row = rowAt(i);
            row.wrapper.animate().cancel();
            row.targetOffset = 0;
            row.wrapper.setTranslationY(0f);
        }
        if (commit && destination != null && destination != source) {
            source.card.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            move.accept(source.id, destination.id);
        } else {
            finished.run();
        }
    }

    private final class Gesture implements View.OnTouchListener {
        private final Row row;
        private float startX, startY, currentY;
        private boolean swiping;
        private boolean crossed, right;
        private final View floating, badge;

        Gesture(Row row, View floating, View badge) { this.badge = badge; this.row = row; this.floating = floating; }

        boolean select() {
            if (!touching || swiping || rows.getChildCount() < 2) return false;
            selected = row;
            target = row;
            pointerY = selectedAtY = currentY;
            selectedAtScroll = viewport.getScrollY();
            row.card.setSelected(true);
            row.card.setBackground(ui.background(ui.tint, 22, ui.accent));
            row.wrapper.setTranslationZ(ui.dp(2));
            row.card.getParent().requestDisallowInterceptTouchEvent(true);
            return true; // Android provides the standard long-press haptic.
        }

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touching = true;
                    swiping = false;
                    crossed = false;
                    startX = event.getRawX();
                    startY = currentY = event.getRawY();
                    return false;
                case MotionEvent.ACTION_MOVE:
                    currentY = event.getRawY();
                    if (selected == row) {
                        pointerY = currentY;
                        updateDrag();
                        scheduleScroll();
                        return true;
                    }
                    float dx = event.getRawX() - startX;
                    if (!swiping && Math.abs(dx) > slop && Math.abs(dx) > 1.25f * Math.abs(currentY - startY)) {
                        swiping = true;
                        right = dx > 0;
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        view.onTouchEvent(cancel);
                        cancel.recycle();
                    }
                    if (!swiping) return false;
                    float distance = Math.max(0f, Math.min(right ? ui.dp(128) : row.wrapper.getWidth(), right ? dx : -dx));
                    row.card.setTranslationX(right ? distance : -distance);
                    badge.setTranslationX(row.card.getTranslationX());
                    View action = right ? floating : row.delete;
                    action.setVisibility(distance > 0 ? View.VISIBLE : View.INVISIBLE);
                    boolean beyond = distance >= threshold();
                    action.setAlpha(beyond ? 1f : .65f);
                    if (beyond && !crossed) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    crossed = beyond;
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    touching = false;
                    boolean commit = event.getActionMasked() == MotionEvent.ACTION_UP;
                    if (selected == row) {
                        view.getParent().requestDisallowInterceptTouchEvent(false);
                        finishDrag(commit);
                        return true;
                    }
                    if (!swiping) return false;
                    boolean triggered = commit && (right ? event.getRawX() - startX : startX - event.getRawX()) >= threshold();
                    row.card.setTranslationX(0f);
                    badge.setTranslationX(0f);
                    row.delete.setVisibility(View.INVISIBLE);
                    floating.setVisibility(View.INVISIBLE);
                    view.getParent().requestDisallowInterceptTouchEvent(false);
                    swiping = false;
                    if (triggered && right) toggleFloating.accept(row.id);
                    else if (triggered) remove.accept(row.id);
                    else finished.run();
                    return true;
                default:
                    return swiping || selected == row;
            }
        }

        private float threshold() {
            if (right) return Math.min(row.wrapper.getWidth() * .26f, ui.dp(88));
            return Math.min(row.wrapper.getWidth() * .32f, ui.dp(112));
        }
    }

    private static final class Row {
        final String id;
        final View wrapper, card, delete;
        final Drawable background;
        int targetOffset;

        Row(String id, View wrapper, View card, View delete, Drawable background) {
            this.id = id;
            this.wrapper = wrapper;
            this.card = card;
            this.delete = delete;
            this.background = background;
        }
    }
}
