package com.cooper.nosceisland;

import android.content.ClipData;
import android.os.Bundle;
import android.view.DragEvent;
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
    private static final int REMOVE = View.generateViewId();
    private final ViewGroup rows;
    private final ScrollView viewport;
    private final int slop;
    private final int actionWidth;
    private final int scrollEdge;
    private final int scrollStep;
    private final BiConsumer<String, String> move;
    private final Consumer<String> remove;
    private final Runnable finished;
    private final Runnable autoScroll = this::advanceScroll;
    private Row dragged;
    private Row previewed;
    private Row drop;
    private float pointerInViewport;
    private String revealed;
    private boolean touching;

    WatchlistGestures(ViewGroup rows, ScrollView viewport, IslandUi ui, int actionWidth,
            BiConsumer<String, String> move, Consumer<String> remove, Runnable finished) {
        this.rows = rows;
        this.viewport = viewport;
        this.actionWidth = actionWidth;
        scrollEdge = ui.dp(44);
        scrollStep = ui.dp(8);
        this.move = move;
        this.remove = remove;
        this.finished = finished;
        slop = ViewConfiguration.get(rows.getContext()).getScaledTouchSlop();
        rows.setOnDragListener((view, event) -> handleDrag(event));
    }

    boolean interacting() { return touching || dragged != null; }
    boolean dragging() { return dragged != null; }

    void attach(View wrapper, View card, View delete, String id, boolean canRemove) {
        Row row = new Row(id, wrapper, card, delete, canRemove);
        wrapper.setTag(row);
        delete.setContentDescription("删除 " + id);
        delete.setOnClickListener(view -> { close(); remove.accept(id); });
        showOffset(row, id.equals(revealed) ? -actionWidth : 0);
        card.setOnTouchListener(new Swipe(row));
        card.setOnLongClickListener(view -> {
            if (!row.canRemove) return false;
            close();
            dragged = row;
            if (card.startDragAndDrop(ClipData.newPlainText("Nosce Island watchlist", id),
                    new View.DragShadowBuilder(card), row, 0)) return true;
            dragged = null;
            return false;
        });
        card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                if (adjacent(row, -1) != null) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(MOVE_UP, "向上移动"));
                if (adjacent(row, 1) != null) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(MOVE_DOWN, "向下移动"));
                if (row.canRemove) info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE, "删除"));
            }

            @Override public boolean performAccessibilityAction(View view, int action, Bundle args) {
                if (action == REMOVE && row.canRemove) {
                    close();
                    remove.accept(id);
                    return true;
                }
                if (action == MOVE_UP || action == MOVE_DOWN) {
                    Row next = adjacent(row, action == MOVE_UP ? -1 : 1);
                    if (next != null) {
                        close();
                        move.accept(id, next.id);
                        return true;
                    }
                }
                return super.performAccessibilityAction(view, action, args);
            }
        });
    }

    void close() { setRevealed(null); }

    private void setRevealed(String id) {
        revealed = id;
        for (int index = 0; index < rows.getChildCount(); index++) {
            Row child = rowAt(index);
            if (child != null) showOffset(child, child.id.equals(id) ? -actionWidth : 0);
        }
    }

    private void showOffset(Row row, float offset) {
        row.delete.setVisibility(row.canRemove && offset < 0 ? View.VISIBLE : View.INVISIBLE);
        row.card.setTranslationX(row.canRemove ? offset : 0);
    }

    private Row rowAt(int index) {
        View child = rows.getChildAt(index);
        return child != null && child.getTag() instanceof Row ? (Row) child.getTag() : null;
    }

    private Row adjacent(Row row, int offset) {
        int index = rows.indexOfChild(row.wrapper);
        return index < 0 ? null : rowAt(index + offset);
    }

    private Row targetAt(float y) {
        int index = rows.indexOfChild(dragged.wrapper);
        Row target = dragged;
        for (int previous = index - 1; previous >= 0; previous--) {
            Row candidate = rowAt(previous);
            if (candidate == null || y >= center(candidate)) break;
            target = candidate;
        }
        for (int next = index + 1; next < rows.getChildCount(); next++) {
            Row candidate = rowAt(next);
            if (candidate == null || y <= center(candidate)) break;
            target = candidate;
        }
        return target;
    }

    private int center(Row row) { return row.wrapper.getTop() + row.wrapper.getHeight() / 2; }

    private void preview(Row target) {
        if (previewed == target) return;
        previewed = target;
        int sourceIndex = rows.indexOfChild(dragged.wrapper);
        int targetIndex = target == null ? sourceIndex : rows.indexOfChild(target.wrapper);
        int extent = dragged.wrapper.getHeight();
        ViewGroup.LayoutParams layout = dragged.wrapper.getLayoutParams();
        if (layout instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) layout;
            extent += margins.topMargin + margins.bottomMargin;
        }
        for (int index = 0; index < rows.getChildCount(); index++) {
            Row row = rowAt(index);
            if (row == null) continue;
            int offset = 0;
            if (row == dragged && target != null) {
                offset = targetIndex > sourceIndex ? target.wrapper.getBottom() - row.wrapper.getBottom()
                        : target.wrapper.getTop() - row.wrapper.getTop();
            } else if (index > sourceIndex && index <= targetIndex) {
                offset = -extent;
            } else if (index >= targetIndex && index < sourceIndex) {
                offset = extent;
            }
            row.wrapper.setTranslationY(offset);
        }
        dragged.wrapper.setAlpha(target == null ? 1f : .24f);
    }

    private void followDrag(float y) {
        pointerInViewport = y + rows.getTop() - viewport.getScrollY();
        preview(targetAt(y));
        viewport.removeCallbacks(autoScroll);
        scheduleScroll();
    }

    private int scrollDirection() {
        if (pointerInViewport < scrollEdge) return -1;
        if (pointerInViewport > viewport.getHeight() - scrollEdge) return 1;
        return 0;
    }

    private void scheduleScroll() {
        int direction = scrollDirection();
        if (direction != 0 && viewport.canScrollVertically(direction)) viewport.postOnAnimation(autoScroll);
    }

    private void advanceScroll() {
        if (dragged == null || previewed == null) return;
        int direction = scrollDirection();
        if (direction == 0 || !viewport.canScrollVertically(direction)) return;
        viewport.scrollBy(0, direction * scrollStep);
        preview(targetAt(pointerInViewport + viewport.getScrollY() - rows.getTop()));
        scheduleScroll();
    }

    private boolean handleDrag(DragEvent event) {
        if (dragged == null || event.getLocalState() != dragged) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED: preview(dragged); return true;
            case DragEvent.ACTION_DRAG_LOCATION: followDrag(event.getY()); return true;
            case DragEvent.ACTION_DRAG_EXITED:
                viewport.removeCallbacks(autoScroll);
                preview(null);
                return true;
            case DragEvent.ACTION_DROP:
                viewport.removeCallbacks(autoScroll);
                drop = targetAt(event.getY());
                return true;
            case DragEvent.ACTION_DRAG_ENDED:
                Row source = dragged;
                Row target = drop;
                viewport.removeCallbacks(autoScroll);
                preview(null);
                dragged = null;
                drop = null;
                touching = false;
                if (event.getResult() && target != null && target != source) move.accept(source.id, target.id);
                else finished.run();
                return true;
            default: return true;
        }
    }

    private final class Swipe implements View.OnTouchListener {
        private final Row row;
        private float startX, startY, offset;
        private boolean swiping;

        Swipe(Row row) { this.row = row; }

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    touching = true;
                    swiping = false;
                    if (!row.id.equals(revealed)) close();
                    startX = event.getRawX();
                    startY = event.getRawY();
                    offset = row.card.getTranslationX();
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - startX;
                    if (!swiping && row.canRemove && dragged == null && Math.abs(dx) > slop
                            && Math.abs(dx) > Math.abs(event.getRawY() - startY) && (dx < 0 || offset < 0)) {
                        swiping = true;
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        // Cancel the View's pending tap and long press when the swipe takes over.
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        view.onTouchEvent(cancel);
                        cancel.recycle();
                    }
                    if (!swiping) return false;
                    showOffset(row, Math.max(-actionWidth, Math.min(0, offset + dx)));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    touching = false;
                    if (!swiping) return false;
                    boolean reveal = event.getActionMasked() == MotionEvent.ACTION_UP
                            && row.card.getTranslationX() < -actionWidth / 2f;
                    setRevealed(reveal ? row.id : null);
                    view.getParent().requestDisallowInterceptTouchEvent(false);
                    swiping = false;
                    return true;
                default: return swiping;
            }
        }
    }

    private static final class Row {
        final String id;
        final View wrapper, card, delete;
        final boolean canRemove;

        Row(String id, View wrapper, View card, View delete, boolean canRemove) {
            this.id = id;
            this.wrapper = wrapper;
            this.card = card;
            this.delete = delete;
            this.canRemove = canRemove;
        }
    }
}
