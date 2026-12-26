package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/** 在等比显示的 1000 × 1000 逻辑画布上预览手势，抬笔后提交整笔。 */
public final class LocalInkView extends View {
    static final float ERASER_RADIUS = 18f;

    private final RectF paper = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Path> finishedPaths = new ArrayList<>();
    private final List<Path> failedPaths = new ArrayList<>();
    private final Map<PendingStroke, Path> savingStrokes = new LinkedHashMap<>();
    private final List<StrokePoint> draft = new ArrayList<>();
    private final Path draftPath = new Path();
    private final int paperColor;
    private final int borderColor;
    private final int hintColor;
    private final int eraserColor;
    private final float hintSize;
    private final String emptyHint;
    private List<Stroke> strokes = Collections.emptyList();
    private List<PendingStroke> failedStrokes = Collections.emptyList();
    private BiConsumer<PendingStroke, Runnable> strokeListener;
    private Consumer<List<StrokePoint>> eraseListener;
    private int pointerId = MotionEvent.INVALID_POINTER_ID;
    private int penColor;
    private float penWidth = 6f;
    private int draftColor;
    private float draftWidth;
    // Opaque RGB values represent pens. Transparent black represents an ordered clear operation.
    static final int PIXEL_ERASE = 0;
    private final PorterDuffXfermode clearInk = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);
    private Bitmap background;
    private boolean pixelEraser;
    private float eraserDiameter = ERASER_RADIUS * 2;

    void setEraserStyle(boolean pixel, float diameter) {
        pixelEraser = pixel;
        eraserDiameter = diameter;
    }

    Bitmap boardBackground() { return background; }

    void setBoardBackground(Bitmap bitmap) {
        background = bitmap;
        invalidate();
    }

    void cancelGesture() {
        resetDraft();
        if (objectLayer != null) objectLayer.cancel();
        if (presence != null) presence.finishPreview();
        invalidate();
    }

    private boolean eraserEnabled;
    private boolean draftUsesEraser;
    private final RemoteCursorOverlay remote = new RemoteCursorOverlay();
    private RoomObjectLayer objectLayer;
    private RoomPresenceSession presence;
    private boolean roomStyle;
    private boolean nightCanvas;

    void configureRoomCanvas(boolean night, RoomObjectLayer objects, RoomPresenceSession presence) {
        roomStyle = true;
        nightCanvas = night;
        objectLayer = objects;
        this.presence = presence;
        invalidate();
    }

    private final Runnable refreshRemoteCursors = () -> {
        invalidate();
        scheduleCursorRefresh(remote.members());
    };

    void showMembers(String page, List<RoomPresenceSession.Member> members) {
        remote.update(page, members);
        invalidate();
        scheduleCursorRefresh(members);
    }

    private void scheduleCursorRefresh(List<RoomPresenceSession.Member> members) {
        long now = android.os.SystemClock.elapsedRealtime();
        long next = Long.MAX_VALUE;
        for (RoomPresenceSession.Member member : members) {
            long fade = member.movedAt() + RemoteCursorOverlay.FADE_AFTER - now;
            long hide = member.receivedAt() + RoomPresenceSession.CURSOR_TTL - now;
            if (fade > 0) next = Math.min(next, fade);
            if (hide > 0) next = Math.min(next, hide);
        }
        removeCallbacks(refreshRemoteCursors);
        if (next != Long.MAX_VALUE) postDelayed(refreshRemoteCursors, next);
    }

    public LocalInkView(Context context, AttributeSet attrs) {
        super(context, attrs);
        penColor = context.getColor(R.color.ink);
        paperColor = context.getColor(R.color.paper);
        borderColor = context.getColor(R.color.paper_edge);
        hintColor = context.getColor(R.color.secondary_text);
        eraserColor = context.getColor(R.color.eraser_trail);
        emptyHint = context.getString(R.string.empty_board_hint);
        hintSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15,
                getResources().getDisplayMetrics());
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    void setOnStrokeFinished(BiConsumer<PendingStroke, Runnable> listener) {
        strokeListener = listener;
    }

    void setOnEraseFinished(Consumer<List<StrokePoint>> listener) {
        eraseListener = listener;
    }

    void setEraserEnabled(boolean enabled) {
        eraserEnabled = enabled;
    }

    void setPenStyle(int color, float width) {
        penColor = color;
        penWidth = width;
    }

    void setStrokes(List<Stroke> visible) {
        if (strokes.equals(visible)) {
            return;
        }
        strokes = visible;
        finishedPaths.clear();
        for (Stroke stroke : strokes) {
            finishedPaths.add(toPath(stroke.points()));
        }
        invalidate();
    }

    void setFailedStrokes(List<PendingStroke> drafts) {
        failedStrokes = drafts;
        failedPaths.clear();
        for (PendingStroke stroke : drafts) {
            failedPaths.add(toPath(stroke.points()));
        }
        invalidate();
    }

    private static Path toPath(List<StrokePoint> points) {
        Path path = new Path();
        path.moveTo(points.get(0).x(), points.get(0).y());
        for (int i = 1; i < points.size(); i++) {
            path.lineTo(points.get(i).x(), points.get(i).y());
        }
        return path;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        resetDraft();
        float side = Math.min(w, h);
        float left = (w - side) / 2f;
        float top = (h - side) / 2f;
        paper.set(left, top, left + side, top + side);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (paper.isEmpty()) {
            return;
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(roomStyle && background == null ? (nightCanvas ? 0xff262335 : 0xfff8f9fc) : paperColor);
        canvas.drawRect(paper, paint);
        if (roomStyle && background == null) {
            float density = getResources().getDisplayMetrics().density;
            float pitch = Math.max(8 * density, paper.width() / 20);
            paint.setColor(nightCanvas ? 0xff514561 : 0xffd9d1e7);
            for (float x = paper.left + pitch / 2; x < paper.right; x += pitch) {
                for (float y = paper.top + pitch / 2; y < paper.bottom; y += pitch) {
                    canvas.drawCircle(x, y, density * 0.7f, paint);
                }
            }
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(borderColor);
            paint.setStrokeWidth(getResources().getDisplayMetrics().density);
            canvas.drawRect(paper, paint);
        }

        if (!roomStyle && background == null && strokes.isEmpty() && draft.isEmpty()
                && failedStrokes.isEmpty() && savingStrokes.isEmpty()) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(hintColor);
            paint.setTextSize(hintSize);
            paint.setTextAlign(Paint.Align.CENTER);
            float baseline = paper.centerY() - (paint.descent() + paint.ascent()) / 2f;
            canvas.drawText(emptyHint, paper.centerX(), baseline, paint);
            return;
        }

        canvas.save();
        canvas.clipRect(paper);
        canvas.translate(paper.left, paper.top);
        float scale = paper.width() / InkPoint.CANVAS_SIZE;
        canvas.scale(scale, scale);
        drawContent(canvas, true);
        float unit = getResources().getDisplayMetrics().density / (scale * getScaleX());
        remote.draw(canvas, objectLayer, unit);
        canvas.restore();
    }

    Bitmap exportBoard() {
        return renderBoard(1000);
    }

    Bitmap renderBoard(int side) {
        Bitmap image = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.drawColor(paperColor);
        canvas.scale(side / 1000f, side / 1000f);
        drawContent(canvas, false);
        return image;
    }

    private void drawContent(Canvas canvas, boolean preview) {
        if (background != null) {
            RectF bounds = new RectF(0, 0, background.getWidth(), background.getHeight());
            android.graphics.Matrix fit = new android.graphics.Matrix();
            fit.setRectToRect(bounds, new RectF(0, 0, 1000, 1000), android.graphics.Matrix.ScaleToFit.CENTER);
            paint.setColor(android.graphics.Color.WHITE);
            paint.setFilterBitmap(true);
            canvas.drawBitmap(background, fit, paint);
        }
        int layer = canvas.saveLayer(0, 0, 1000, 1000, null);
        for (int i = 0; i < strokes.size(); i++) {
            Stroke stroke = strokes.get(i);
            drawInk(canvas, stroke.points(), finishedPaths.get(i), stroke.color(), stroke.width());
        }
        if (!preview) {
            canvas.restoreToCount(layer);
            if (objectLayer != null) objectLayer.draw(canvas, false);
            return;
        }
        for (int i = 0; i < failedStrokes.size(); i++) {
            PendingStroke stroke = failedStrokes.get(i);
            drawInk(canvas, stroke.points(), failedPaths.get(i),
                    stroke.color() == PIXEL_ERASE ? PIXEL_ERASE : ColorUtils.setAlphaComponent(stroke.color(), 115), stroke.width());
        }
        for (Map.Entry<PendingStroke, Path> entry : savingStrokes.entrySet()) {
            PendingStroke stroke = entry.getKey();
            drawInk(canvas, stroke.points(), entry.getValue(), stroke.color(), stroke.width());
        }
        if (!draft.isEmpty()) {
            drawInk(canvas, draft, draftPath,
                    draftUsesEraser && !pixelEraser ? eraserColor : draftColor,
                    draftWidth);
        }
        canvas.restore();
        if (objectLayer != null) objectLayer.draw(canvas, true);
    }

    private void drawInk(Canvas canvas, List<StrokePoint> points, Path path, int color, float width) {
        paint.setXfermode(color == PIXEL_ERASE ? clearInk : null);
        paint.setColor(color == PIXEL_ERASE ? android.graphics.Color.BLACK : color);
        if (points.size() == 1) {
            StrokePoint dot = points.get(0);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(dot.x(), dot.y(), width / 2f, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(width);
            canvas.drawPath(path, paint);
        }
        paint.setXfermode(null);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (objectLayer != null && objectLayer.handlesTouch()) {
            if (!isEnabled() || paper.isEmpty()) return false;
            float x = coordinate(event.getX() - paper.left), y = coordinate(event.getY() - paper.top);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && !paper.contains(event.getX(), event.getY())) return false;
            objectLayer.touch(action, x, y, 10 * getResources().getDisplayMetrics().density
                    * InkPoint.CANVAS_SIZE / (paper.width() * getScaleX()));
            if (presence != null && action != MotionEvent.ACTION_CANCEL) {
                presence.pointer(x, y, Collections.emptyList(), 0, 4);
            }
            if (action == MotionEvent.ACTION_UP) performClick();
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!isEnabled() || !paper.contains(event.getX(), event.getY())) {
                    return false;
                }
                resetDraft();
                pointerId = event.getPointerId(0);
                draftUsesEraser = eraserEnabled;
                draftColor = eraserEnabled && pixelEraser ? PIXEL_ERASE : penColor;
                draftWidth = eraserEnabled ? eraserDiameter : penWidth;
                addPoint(event.getX(), event.getY());
                break;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                int index = event.findPointerIndex(pointerId);
                if (index < 0) {
                    resetDraft();
                    break;
                }
                for (int i = 0; i < event.getHistorySize(); i++) {
                    addPoint(event.getHistoricalX(index, i), event.getHistoricalY(index, i));
                }
                addPoint(event.getX(index), event.getY(index));
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if ((event.getFlags() & MotionEvent.FLAG_CANCELED) == 0) {
                        if (draft.size() == 1) {
                            performClick();
                        }
                        finishDraft();
                    }
                    resetDraft();
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerId(event.getActionIndex()) == pointerId) {
                    resetDraft();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                resetDraft();
                break;
            default:
                break;
        }
        if (presence != null) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                if (pointerId != MotionEvent.INVALID_POINTER_ID) presence.pointer(
                        coordinate(event.getX() - paper.left), coordinate(event.getY() - paper.top),
                        draftUsesEraser ? Collections.emptyList() : draft, draftColor, draftWidth);
            } else presence.finishPreview();
        }
        invalidate();
        return true;
    }

    private void finishDraft() {
        if (draftUsesEraser && draftColor != PIXEL_ERASE) {
            if (eraseListener != null) {
                eraseListener.accept(new ArrayList<>(draft));
            }
        } else if (strokeListener != null) {
            PendingStroke stroke = new PendingStroke(draftColor, draftWidth, draft);
            savingStrokes.put(stroke, new Path(draftPath));
            strokeListener.accept(stroke, () -> {
                savingStrokes.remove(stroke);
                invalidate();
            });
        }
    }

    private void addPoint(float x, float y) {
        int logicalX = coordinate(x - paper.left);
        int logicalY = coordinate(y - paper.top);
        StrokePoint point = new StrokePoint(logicalX, logicalY);
        if (draft.isEmpty()) {
            draftPath.moveTo(logicalX, logicalY);
        } else if (point.equals(draft.get(draft.size() - 1))) {
            return;
        } else {
            draftPath.lineTo(logicalX, logicalY);
        }
        draft.add(point);
    }

    private int coordinate(float offset) {
        int value = Math.round(offset * InkPoint.CANVAS_SIZE / paper.width());
        return draftUsesEraser && draftColor != PIXEL_ERASE ? value : Math.max(0, Math.min(InkPoint.CANVAS_SIZE, value));
    }

    private void resetDraft() {
        pointerId = MotionEvent.INVALID_POINTER_ID;
        draft.clear();
        draftPath.rewind();
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
