package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Positions independently stored square boards in one scrollable document. */
public final class BoardViewport extends FrameLayout {
    interface Listener {
        void showPreview(BoardFiles.Page page, LocalInkView view);
        void hidePreview(LocalInkView view);
        void select(int index);
    }

    private final Map<BoardFiles.Page, LocalInkView> previews = new HashMap<>();
    private final List<BoardFiles.Page> previewKeys = new ArrayList<>();
    private final Map<BoardFiles.Page, Integer> positions = new HashMap<>();
    private List<BoardFiles.Page> pages = Collections.emptyList();
    private LocalInkView editor;
    private Listener listener;
    private int active;
    private float zoom = 1f;
    private float offsetX, offsetY;
    private float lastX, lastY, lastSpan;
    private boolean browsing, navigating, moved, drawing;
    private final List<MotionEvent> deferred = new ArrayList<>();
    private final Runnable beginDrawing = this::flushDrawing;
    private int pendingJump = -1;
    private java.util.function.IntConsumer zoomListener;

    public BoardViewport(Context context, AttributeSet attrs) {
        super(context, attrs);
        setMotionEventSplittingEnabled(false);
    }

    void initialize(LocalInkView editor, Listener listener) {
        this.editor = editor;
        this.listener = listener;
    }

    void setBrowsing(boolean value) {
        browsing = value;
    }

    void setPages(List<BoardFiles.Page> value, int selected) {
        pages = value;
        positions.clear();
        for (int i = 0; i < pages.size(); i++) positions.put(pages.get(i), i);
        active = selected;
        positionPages();
    }

    void jumpTo(int index) {
        pendingJump = index;
        positionPages();
    }

    void onZoom(java.util.function.IntConsumer listener) {
        zoomListener = listener;
        reportZoom();
    }

    void zoomBy(float factor) {
        if (pages.isEmpty() || getWidth() == 0) return;
        changeView(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f, getHeight() / 2f, factor);
    }

    void resetView() {
        zoom = 1;
        offsetX = (side() - getWidth()) / 2;
        jumpTo(active);
        reportZoom();
    }

    private void reportZoom() {
        if (zoomListener != null) zoomListener.accept(Math.round(zoom * 100));
    }

    private void changeView(float beforeX, float beforeY, float afterX, float afterY, float factor) {
        float oldSide = side(), oldStride = stride();
        zoom = Math.max(0.5f, Math.min(4f, zoom * factor));
        offsetX = (offsetX + beforeX) * side() / oldSide - afterX;
        float documentY = offsetY + beforeY;
        int anchor = pageAt(documentY, oldStride);
        offsetY = anchor * stride() + (documentY - anchor * oldStride) * side() / oldSide - afterY;
        positionPages();
        reportZoom();
    }

    private int baseSide(int width, int height) {
        return Math.min(width, height);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Measure the square sheet before FrameLayout lays it out with its pan offset.
        // Changing its LayoutParams in onSizeChanged is too late for the first frame.
        if (!pages.isEmpty() && MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
                && MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) {
            int base = baseSide(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            for (int i = 0; i < getChildCount(); i++) {
                LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
                params.width = params.height = base;
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private float side() { return baseSide(getWidth(), getHeight()) * zoom; }
    private float stride() { return side() + 4 * getResources().getDisplayMetrics().density; }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (oldw == 0) offsetX = (side() - w) / 2f;
        positionPages();
    }

    LocalInkView previewOf(BoardFiles.Page page) {
        return previews.get(page);
    }

    private void positionPages() {
        if (editor == null || pages.isEmpty() || getWidth() == 0 || getHeight() == 0) return;
        float stride = stride();
        if (pendingJump >= 0) {
            offsetY = pendingJump * stride;
            pendingJump = -1;
        }
        offsetX = clampOffset(offsetX, side() - getWidth());
        offsetY = clampOffset(offsetY, (pages.size() - 1) * stride + side() - getHeight());
        int first = pageAt(offsetY);
        int last = pageAt(offsetY + getHeight());
        for (int i = previewKeys.size() - 1; i >= 0; i--) {
            BoardFiles.Page page = previewKeys.get(i);
            Integer index = positions.get(page);
            if (index == null || index < first || index > last || index == active) {
                previewKeys.remove(i);
                LocalInkView view = previews.remove(page);
                listener.hidePreview(view);
                removeView(view);
            }
        }
        place(editor, active);
        for (int i = first; i <= last; i++) {
            if (i == active) continue;
            BoardFiles.Page page = pages.get(i);
            LocalInkView view = previews.get(page);
            if (view == null) {
                view = new LocalInkView(getContext(), null);
                view.setEnabled(false);
                previews.put(page, view);
                previewKeys.add(page);
                addView(view);
                listener.showPreview(page, view);
            }
            place(view, i);
        }
    }

    private static float clampOffset(float offset, float overflow) {
        return overflow < 0 ? overflow / 2f : Math.max(0, Math.min(overflow, offset));
    }

    private int pageAt(float y) {
        return pageAt(y, stride());
    }

    private void place(View view, int index) {
        LayoutParams params = (LayoutParams) view.getLayoutParams();
        int base = baseSide(getWidth(), getHeight());
        if (params.width != base || params.height != base) {
            params.width = params.height = base;
            view.setLayoutParams(params);
        }
        view.setPivotX(0);
        view.setPivotY(0);
        view.setScaleX(zoom);
        view.setScaleY(zoom);
        view.setTranslationX(-offsetX);
        view.setTranslationY(index * stride() - offsetY);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (pages.isEmpty()) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            clearDeferredDrawing();
            drawing = false;
            navigating = browsing;
            moved = false;
            remember(event, -1);
            if (!navigating) {
                deferred.add(MotionEvent.obtain(event));
                if (event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS
                        && event.getToolType(0) != MotionEvent.TOOL_TYPE_ERASER) postDelayed(beginDrawing, 35);
                else flushDrawing();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            clearDeferredDrawing();
            if (drawing) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                drawing = false;
            }
            navigating = true;
            remember(event, -1);
            return true;
        }
        if (!navigating) {
            if (!deferred.isEmpty()) {
                if (action == MotionEvent.ACTION_CANCEL) clearDeferredDrawing();
                else {
                    deferred.add(MotionEvent.obtain(event));
                    if (action == MotionEvent.ACTION_UP) flushDrawing();
                }
            } else if (drawing) {
                super.dispatchTouchEvent(event);
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) drawing = false;
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            float previousX = lastX, previousY = lastY, previousSpan = lastSpan;
            remember(event, -1);
            changeView(previousX, previousY, lastX, lastY,
                    previousSpan > 0 && lastSpan > 0 ? lastSpan / previousSpan : 1);
            moved = true;
        } else if (action == MotionEvent.ACTION_POINTER_UP) {
            remember(event, event.getActionIndex());
        } else if (action == MotionEvent.ACTION_UP) {
            int index = pageAt(offsetY + (moved ? getHeight() / 2f : event.getY()));
            if (index != active) listener.select(index);
        }
        return true;
    }

    private void flushDrawing() {
        if (deferred.isEmpty()) return;
        MotionEvent down = deferred.get(0);
        int hit = pageAt(offsetY + down.getY());
        if (hit != active) listener.select(hit);
        else {
            drawing = super.dispatchTouchEvent(down);
            if (drawing) {
                for (int i = 1; i < deferred.size(); i++) super.dispatchTouchEvent(deferred.get(i));
            }
        }
        clearDeferredDrawing();
    }

    private void clearDeferredDrawing() {
        removeCallbacks(beginDrawing);
        for (MotionEvent event : deferred) event.recycle();
        deferred.clear();
    }

    @Override protected void onDetachedFromWindow() {
        clearDeferredDrawing();
        super.onDetachedFromWindow();
    }

    private int pageAt(float y, float stride) {
        return Math.max(0, Math.min(pages.size() - 1, (int)Math.floor(y / stride)));
    }

    private void remember(MotionEvent event, int skip) {
        int a = skip == 0 ? 1 : 0;
        int b = a + 1;
        if (b == skip) b++;
        lastX = event.getX(a);
        lastY = event.getY(a);
        lastSpan = 0;
        if (b < event.getPointerCount()) {
            float dx = event.getX(b) - lastX, dy = event.getY(b) - lastY;
            lastX += dx / 2;
            lastY += dy / 2;
            lastSpan = (float)Math.hypot(dx, dy);
        }
    }
}
