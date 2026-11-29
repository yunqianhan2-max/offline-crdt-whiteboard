package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.graphics.Canvas;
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
import java.util.List;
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
    private Consumer<PendingStroke> strokeListener;
    private Consumer<List<StrokePoint>> eraseListener;
    private int pointerId = MotionEvent.INVALID_POINTER_ID;
    private int penColor;
    private float penWidth = 6f;
    private int draftColor;
    private float draftWidth;
    private boolean eraserEnabled;
    private boolean draftUsesEraser;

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

    void setOnStrokeFinished(Consumer<PendingStroke> listener) {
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
        paint.setColor(paperColor);
        canvas.drawRect(paper, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(borderColor);
        paint.setStrokeWidth(getResources().getDisplayMetrics().density);
        canvas.drawRect(paper, paint);

        if (strokes.isEmpty() && draft.isEmpty() && failedStrokes.isEmpty()) {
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
        for (int i = 0; i < strokes.size(); i++) {
            Stroke stroke = strokes.get(i);
            drawInk(canvas, stroke.points(), finishedPaths.get(i), stroke.color(), stroke.width());
        }
        for (int i = 0; i < failedStrokes.size(); i++) {
            PendingStroke stroke = failedStrokes.get(i);
            drawInk(canvas, stroke.points(), failedPaths.get(i),
                    ColorUtils.setAlphaComponent(stroke.color(), 115), stroke.width());
        }
        if (!draft.isEmpty()) {
            drawInk(canvas, draft, draftPath,
                    draftUsesEraser ? eraserColor : draftColor,
                    draftUsesEraser ? 2 * ERASER_RADIUS : draftWidth);
        }
        canvas.restore();
    }

    private void drawInk(Canvas canvas, List<StrokePoint> points, Path path, int color, float width) {
        paint.setColor(color);
        if (points.size() == 1) {
            StrokePoint dot = points.get(0);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(dot.x(), dot.y(), width / 2f, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(width);
            canvas.drawPath(path, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!isEnabled() || !paper.contains(event.getX(), event.getY())) {
                    return false;
                }
                resetDraft();
                pointerId = event.getPointerId(0);
                draftUsesEraser = eraserEnabled;
                draftColor = penColor;
                draftWidth = penWidth;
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
        invalidate();
        return true;
    }

    private void finishDraft() {
        if (draftUsesEraser) {
            if (eraseListener != null) {
                eraseListener.accept(new ArrayList<>(draft));
            }
        } else if (strokeListener != null) {
            strokeListener.accept(new PendingStroke(draftColor, draftWidth, draft));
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
        return draftUsesEraser ? value : Math.max(0, Math.min(InkPoint.CANVAS_SIZE, value));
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
