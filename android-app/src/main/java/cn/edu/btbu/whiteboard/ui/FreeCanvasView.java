package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.LINE_WIDTH;
import static cn.edu.btbu.whiteboard.core.ObjectProperty.LOCKED;
import static cn.edu.btbu.whiteboard.core.ObjectProperty.PATH;
import static cn.edu.btbu.whiteboard.core.ObjectProperty.POSITION;
import static cn.edu.btbu.whiteboard.core.ObjectProperty.SIZE;
import static cn.edu.btbu.whiteboard.core.ObjectProperty.WORLD_LIMIT;
import cn.edu.btbu.whiteboard.core.ObjectProperty.Position;
import cn.edu.btbu.whiteboard.core.ObjectProperty.Size;

final class FreeCanvasView extends View {
    interface Listener {
        void selection(BoardObject object);
        void create(ObjectType type, Map<ObjectProperty<?>, Object> values);
        void transform(String id, Map<ObjectProperty<?>, ?> values);
        void erase(String id);
        void zoom(int percent);
    }

    static final int DOTS = 0, GRID = 1, PLAIN = 2;
    private static final float MIN_ZOOM = 0.02f, MAX_ZOOM = 6f;
    private final ObjectScene scene = new ObjectScene();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path preview = new Path();
    private final List<PointF> points = new ArrayList<>();
    private final float density;
    private final int slop;
    private final boolean dark;
    private List<BoardObject> objects = Collections.emptyList();
    private Listener listener;
    private ObjectType tool;
    private boolean erasing, editsEnabled, navigating, moved, resizing, miniMap = true;
    private int background = DOTS;
    private int color = ObjectScene.INK;
    private float fontSize = 22, lineWidth = 4;
    private float scale, tx, ty, lastX, lastY, span, screenX, screenY;
    private PointF start;
    private BoardObject selected;
    private RectF original, draft;

    FreeCanvasView(Context context, boolean dark) {
        super(context);
        this.dark = dark;
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setContentDescription("自由画布");
    }

    void listener(Listener value) { listener = value; }
    void setEditing(boolean enabled) { editsEnabled = enabled; }

    void setStyle(int color, float fontSize, float lineWidth) {
        this.color = color;
        this.fontSize = fontSize;
        this.lineWidth = lineWidth;
    }

    void setTool(ObjectType type, boolean erase) {
        tool = type;
        erasing = erase;
        cancelGesture();
        if (type != null || erase) select(null);
    }

    void setObjects(List<BoardObject> value) {
        objects = value;
        scene.reset();
        if (selected != null) {
            String id = selected.getObjectId();
            select(objects.stream().filter(object -> object.getObjectId().equals(id)).findFirst().orElse(null));
        }
        invalidate();
    }

    void focus(String id) {
        select(objects.stream().filter(object -> object.getObjectId().equals(id)).findFirst().orElse(null));
    }

    void setGrid(int value) { background = value; invalidate(); }
    void setMiniMap(boolean value) { miniMap = value; invalidate(); }
    boolean hasMiniMap() { return miniMap; }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if (oldw == 0) resetView();
        else {
            tx += (w - oldw) / 2f;
            ty += (h - oldh) / 2f;
        }
    }

    void resetView() {
        setCamera(density, getWidth() / 2f, getHeight() / 2f);
    }

    void fitView() {
        RectF bounds = ObjectScene.bounds(objects);
        if (bounds.isEmpty()) { resetView(); return; }
        float padding = 64 * density;
        float zoom = Math.min((getWidth() - padding) / bounds.width(),
                (getHeight() - padding) / bounds.height());
        float next = Math.max(MIN_ZOOM * density, Math.min(density * 2, zoom));
        setCamera(next, getWidth() / 2f - bounds.centerX() * next,
                getHeight() / 2f - bounds.centerY() * next);
    }

    void zoomBy(float factor) {
        moveCamera(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f, getHeight() / 2f, factor);
    }

    private void setCamera(float value, float x, float y) {
        scale = value;
        tx = getWidth() / 2f - limit((getWidth() / 2f - x) / scale) * scale;
        ty = getHeight() / 2f - limit((getHeight() / 2f - y) / scale) * scale;
        if (listener != null) listener.zoom(Math.round(scale / density * 100));
        invalidate();
    }

    private void moveCamera(float beforeX, float beforeY, float afterX, float afterY, float factor) {
        float next = Math.max(MIN_ZOOM * density, Math.min(MAX_ZOOM * density, scale * factor));
        setCamera(next, afterX - (beforeX - tx) * next / scale, afterY - (beforeY - ty) * next / scale);
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(dark ? 0xff242233 : 0xfff7f7fb);
        if (scale <= 0) return;
        drawGrid(canvas);
        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        RectF viewport = viewport();
        for (BoardObject object : objects) {
            RectF box = object == selected && draft != null && original != null ? draft : ObjectScene.bounds(object);
            if (ObjectScene.value(object, ObjectProperty.ROTATION, 0f) == 0) {
                RectF visibleBounds = new RectF(box);
                float width = ObjectScene.value(object, LINE_WIDTH, 4f);
                visibleBounds.inset(-width, -width);
                if (!RectF.intersects(viewport, visibleBounds)) continue;
            }
            scene.draw(canvas, object, box, false);
        }
        if (selected != null) drawSelection(canvas);
        if (tool != null && start != null && !navigating) drawDraft(canvas);
        canvas.restore();
        if (miniMap && !objects.isEmpty()) drawMiniMap(canvas);
    }

    private void drawGrid(Canvas canvas) {
        if (background == PLAIN) return;
        float pitch = 24 * scale;
        while (pitch < 15 * density) pitch *= 2;
        paint.setColor(dark ? 0xff474159 : 0xffd6d1e5);
        paint.setStyle(Paint.Style.FILL);
        paint.setStrokeWidth(density * 0.6f);
        for (float x = tx % pitch; x < getWidth(); x += pitch) {
            if (background == GRID) canvas.drawLine(x, 0, x, getHeight(), paint);
            else for (float y = ty % pitch; y < getHeight(); y += pitch) {
                canvas.drawCircle(x, y, density, paint);
            }
        }
        if (background == GRID) {
            for (float y = ty % pitch; y < getHeight(); y += pitch) canvas.drawLine(0, y, getWidth(), y, paint);
        }
    }

    private RectF viewport() {
        return new RectF(-tx / scale, -ty / scale, (getWidth() - tx) / scale, (getHeight() - ty) / scale);
    }

    private void drawMiniMap(Canvas canvas) {
        RectF view = viewport();
        RectF world = ObjectScene.bounds(objects);
        world.union(view);
        RectF panel = new RectF(getWidth() - 100 * density, 12 * density,
                getWidth() - 12 * density, 76 * density);
        paint.setColor(dark ? 0xee363247 : 0xeeffffff);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(panel, 8 * density, 8 * density, paint);
        panel.inset(7 * density, 7 * density);
        float factor = Math.min(panel.width() / world.width(), panel.height() / world.height());
        canvas.save();
        canvas.clipRect(panel);
        canvas.translate(panel.centerX() - world.centerX() * factor, panel.centerY() - world.centerY() * factor);
        canvas.scale(factor, factor);
        for (BoardObject object : objects) scene.draw(canvas, object, ObjectScene.bounds(object), true);
        paint.setColor(0xff8a72d6);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density / factor);
        canvas.drawRect(view, paint);
        canvas.restore();
    }

    private void drawSelection(Canvas canvas) {
        RectF rect = draft == null ? ObjectScene.bounds(selected) : draft;
        boolean locked = ObjectScene.value(selected, LOCKED, false);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * density / scale);
        paint.setColor(locked ? 0xff9a92aa : ObjectScene.PURPLE);
        canvas.save();
        canvas.rotate(ObjectScene.value(selected, ObjectProperty.ROTATION, 0f), rect.centerX(), rect.centerY());
        canvas.drawRect(rect, paint);
        if (!locked) {
            float r = 5 * density / scale;
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(rect.right, rect.bottom, r, paint);
        }
        canvas.restore();
    }

    private void drawDraft(Canvas canvas) {
        if (draft == null) return;
        paint.setColor(color);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(lineWidth);
        if (tool == ObjectType.HIGHLIGHT) paint.setAlpha(105);
        if (ObjectScene.isPath(tool)) {
            preview.rewind();
            PointF first = points.get(0);
            preview.moveTo(first.x, first.y);
            for (int i = 1; i < points.size(); i++) preview.lineTo(points.get(i).x, points.get(i).y);
            if (points.size() == 1) canvas.drawPoint(first.x, first.y, paint);
            else canvas.drawPath(preview, paint);
        } else {
            paint.setStrokeWidth(1.5f * density / scale);
            canvas.drawRect(draft, paint);
        }
    }

    private void select(BoardObject object) {
        selected = object;
        listener.selection(object);
        invalidate();
    }

    private BoardObject hit(PointF point) {
        for (int i = objects.size() - 1; i >= 0; i--) {
            BoardObject object = objects.get(i);
            if (scene.hit(object, ObjectScene.bounds(object), point.x, point.y, 8 * density / scale)) return object;
        }
        return null;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                begin(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelGesture();
                navigating = true;
                remember(event, -1);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (navigating) {
                    float x = lastX, y = lastY, previousSpan = span;
                    remember(event, -1);
                    moveCamera(x, y, lastX, lastY, span > 0 && previousSpan > 0 ? span / previousSpan : 1);
                } else if (start != null) {
                    for (int i = 0; i < event.getHistorySize() && tool != null && isInk(); i++) {
                        sample(world(event.getHistoricalX(i), event.getHistoricalY(i)));
                    }
                    drag(event.getX(), event.getY());
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (navigating) remember(event, event.getActionIndex());
                return true;
            case MotionEvent.ACTION_UP:
                if (start != null && !navigating) finishGesture(event.getX(), event.getY());
                cancelGesture();
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                cancelGesture();
                return true;
            default: return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    private void begin(float x, float y) {
        cancelGesture();
        screenX = lastX = x;
        screenY = lastY = y;
        start = world(x, y);
        if (!editsEnabled) {
            navigating = true;
            return;
        }
        if (tool != null) {
            points.add(start);
            return;
        }
        if (erasing) return;
        if (selected != null && !ObjectScene.value(selected, LOCKED, false)) {
            RectF box = ObjectScene.bounds(selected);
            PointF handle = ObjectScene.rotate(box.right, box.bottom, box.centerX(), box.centerY(),
                    ObjectScene.value(selected, ObjectProperty.ROTATION, 0f));
            resizing = Math.hypot(start.x - handle.x, start.y - handle.y) < 20 * density / scale;
        }
        if (!resizing) select(hit(start));
        if (selected != null && !ObjectScene.value(selected, LOCKED, false)) original = ObjectScene.bounds(selected);
    }

    private void drag(float x, float y) {
        if (Math.hypot(x - screenX, y - screenY) >= slop) moved = true;
        PointF at = world(x, y);
        if (tool != null) {
            if (isInk()) sample(at);
            else {
                while (points.size() > 1) points.remove(points.size() - 1);
                points.add(at);
            }
            draft = hull(points);
        } else if (moved && original != null) {
            draft = new RectF(original);
            float dx = at.x - start.x, dy = at.y - start.y;
            if (resizing) {
                float angle = ObjectScene.value(selected, ObjectProperty.ROTATION, 0f);
                PointF delta = ObjectScene.rotate(dx, dy, 0, 0, -angle);
                float dw = Math.min(WORLD_LIMIT, Math.max(12, original.width() + delta.x)) - original.width();
                float dh = Math.min(WORLD_LIMIT, Math.max(12, original.height() + delta.y)) - original.height();
                PointF half = ObjectScene.rotate(dw / 2, dh / 2, 0, 0, angle);
                draft.inset(-dw / 2, -dh / 2);
                draft.offset(half.x, half.y);
            } else draft.offset(dx, dy);
            draft.offsetTo(limit(draft.left), limit(draft.top));
        } else if (moved && !erasing) {
            moveCamera(lastX, lastY, x, y, 1);
        }
        lastX = x;
        lastY = y;
        invalidate();
    }

    private void finishGesture(float x, float y) {
        drag(x, y);
        if (erasing) {
            BoardObject target = hit(world(x, y));
            if (target != null && !ObjectScene.value(target, LOCKED, false)) listener.erase(target.getObjectId());
        } else if (tool != null) {
            RectF rect = draft;
            if (!ObjectScene.isPath(tool) && !moved) {
                float width = tool == ObjectType.STICKY_NOTE ? 170 : 150;
                float height = tool == ObjectType.TEXT ? 82 : 118;
                rect = new RectF(limit(start.x - width / 2), limit(start.y - height / 2),
                        limit(start.x - width / 2) + width, limit(start.y - height / 2) + height);
            }
            if (rect == null) return;
            int textColor = color == ObjectScene.INK && tool == ObjectType.STICKY_NOTE
                    ? Color.WHITE : ObjectScene.INK;
            if (tool == ObjectType.TEXT) textColor = color;
            Map<ObjectProperty<?>, Object> style = ObjectScene.values(rect, color, textColor, "", fontSize, lineWidth);
            if (ObjectScene.isPath(tool)) style.put(PATH, ObjectScene.encodePath(points, rect, tool));
            listener.create(tool, style);
        } else if (moved && original != null && draft != null && !draft.equals(original)) {
            Map<ObjectProperty<?>, Object> values = new java.util.HashMap<>();
            if (draft.left != original.left || draft.top != original.top) {
                values.put(POSITION, new Position(draft.left, draft.top));
            }
            if (resizing) values.put(SIZE, new Size(draft.width(), draft.height()));
            listener.transform(selected.getObjectId(), values);
        }
    }

    private boolean isInk() { return tool == ObjectType.STROKE || tool == ObjectType.HIGHLIGHT; }

    private void sample(PointF at) {
        if (points.size() >= 2048) {
            for (int i = points.size() - 2; i > 0; i -= 2) points.remove(i);
        }
        PointF previous = points.get(points.size() - 1);
        if (Math.hypot(at.x - previous.x, at.y - previous.y) * scale > density) points.add(at);
    }

    private static RectF hull(List<PointF> points) {
        PointF first = points.get(0);
        float left = first.x, top = first.y, right = left, bottom = top;
        for (PointF point : points) {
            left = Math.min(left, point.x);
            top = Math.min(top, point.y);
            right = Math.max(right, point.x);
            bottom = Math.max(bottom, point.y);
        }
        return new RectF(left, top, Math.min(WORLD_LIMIT + left, Math.max(left + 1, right)),
                Math.min(WORLD_LIMIT + top, Math.max(top + 1, bottom)));
    }

    private void remember(MotionEvent event, int skip) {
        int a = skip == 0 ? 1 : 0;
        int b = a + 1;
        if (b == skip) b++;
        lastX = event.getX(a);
        lastY = event.getY(a);
        span = 0;
        if (b < event.getPointerCount()) {
            float dx = event.getX(b) - lastX, dy = event.getY(b) - lastY;
            span = (float) Math.hypot(dx, dy);
            lastX += dx / 2;
            lastY += dy / 2;
        }
    }

    private PointF world(float x, float y) { return new PointF(limit((x - tx) / scale), limit((y - ty) / scale)); }
    private static float limit(float x) { return Math.max(-WORLD_LIMIT, Math.min(WORLD_LIMIT, x)); }

    private void cancelGesture() {
        navigating = moved = resizing = false;
        start = null;
        draft = original = null;
        points.clear();
        span = 0;
        invalidate();
    }

    static Bitmap render(List<BoardObject> objects, RectF area, int width, int height, boolean thumbnail) {
        return render(objects, area, width, height, thumbnail, false);
    }

    static Bitmap render(List<BoardObject> objects, RectF area, int width, int height, boolean thumbnail, boolean dark) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(dark ? 0xff242233 : 0xfffaf8ff);
        if (area.isEmpty()) return bitmap;
        ObjectScene scene = new ObjectScene();
        float inset = thumbnail ? 9 : 24;
        float scale = Math.min((width - inset * 2) / area.width(), (height - inset * 2) / area.height());
        canvas.translate(width / 2f - area.centerX() * scale, height / 2f - area.centerY() * scale);
        canvas.scale(scale, scale);
        for (BoardObject object : objects) {
            scene.drawForPaper(canvas, object, ObjectScene.bounds(object), thumbnail, dark);
        }
        return bitmap;
    }

    RectF exportViewport() { return viewport(); }
}
