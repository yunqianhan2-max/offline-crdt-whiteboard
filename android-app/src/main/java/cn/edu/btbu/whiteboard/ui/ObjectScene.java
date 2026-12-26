package cn.edu.btbu.whiteboard.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;

final class ObjectScene {
    static final int NIGHT_INK = 0xffe5dff4;
    static final int INK = 0xff302b40;
    static final int PURPLE = 0xff7766c9;
    static final int[] COLORS = {0xffffe69b, 0xffefcff0, 0xffdcd3fb, 0xffc8eadb, 0xffbfe2ff, INK};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Map<String, float[]> paths = new HashMap<>();
    private final Path path = new Path();

    void reset() { paths.clear(); }

    static Map<ObjectProperty<?>, Object> values(RectF rect, int color, int textColor,
                                                String text, float font, float width) {
        Map<ObjectProperty<?>, Object> values = new HashMap<>();
        values.put(POSITION, new Position(rect.left, rect.top));
        values.put(SIZE, new Size(rect.width(), rect.height()));
        values.put(COLOR, color);
        values.put(TEXT_COLOR, textColor);
        values.put(TEXT, text);
        values.put(FONT_SIZE, font);
        values.put(LINE_WIDTH, width);
        values.put(LOCKED, false);
        values.put(VISIBLE, true);
        values.put(ROTATION, 0f);
        values.put(Z_ORDER, 0);
        return values;
    }

    static RectF bounds(BoardObject object) {
        Position p = object.get(POSITION);
        Size s = object.get(SIZE);
        return new RectF(p.getX(), p.getY(), p.getX() + s.getWidth(), p.getY() + s.getHeight());
    }

    static RectF bounds(List<BoardObject> objects) {
        RectF result = new RectF();
        for (BoardObject object : objects) result.union(paddedBounds(object));
        return result;
    }

    static RectF paddedBounds(BoardObject object) {
        RectF rect = bounds(object);
        float angle = (float) Math.toRadians(value(object, ROTATION, 0f));
        float halfWidth = (Math.abs((float) Math.cos(angle)) * rect.width()
                + Math.abs((float) Math.sin(angle)) * rect.height()) / 2;
        float halfHeight = (Math.abs((float) Math.sin(angle)) * rect.width()
                + Math.abs((float) Math.cos(angle)) * rect.height()) / 2;
        float pad = value(object, LINE_WIDTH, 4f);
        return new RectF(rect.centerX() - halfWidth - pad, rect.centerY() - halfHeight - pad,
                rect.centerX() + halfWidth + pad, rect.centerY() + halfHeight + pad);
    }

    static <T> T value(BoardObject object, ObjectProperty<T> property, T fallback) {
        T v = object.get(property);
        return v == null ? fallback : v;
    }

    static boolean isPath(ObjectType type) {
        return type == ObjectType.STROKE || type == ObjectType.HIGHLIGHT || type == ObjectType.LINE
                || type == ObjectType.ARROW || type == ObjectType.ELBOW;
    }

    static boolean hasText(ObjectType type) {
        return type == ObjectType.STICKY_NOTE || type == ObjectType.TEXT;
    }

    void draw(Canvas canvas, BoardObject object, RectF rect, boolean miniature) {
        draw(canvas, object, rect, miniature, null);
    }

    void drawForPaper(Canvas canvas, BoardObject object, RectF rect, boolean miniature, boolean dark) {
        draw(canvas, object, rect, miniature, dark);
    }

    private static int paperInk(int color, Boolean dark) {
        if (dark == null) return color;
        if (!dark && color == NIGHT_INK) return INK;
        if (dark && color == INK) return NIGHT_INK;
        return color;
    }

    private void draw(Canvas canvas, BoardObject object, RectF rect, boolean miniature, Boolean darkPaper) {
        ObjectType type = object.getType();
        canvas.save();
        canvas.rotate(value(object, ROTATION, 0f), rect.centerX(), rect.centerY());
        int color = value(object, COLOR, PURPLE);
        paint.setColor(isPath(type) ? paperInk(color, darkPaper) : color);
        int textColor = value(object, TEXT_COLOR, INK);
        if (type == ObjectType.TEXT) textColor = paperInk(textColor, darkPaper);
        paint.setStyle(Paint.Style.FILL);
        if (isPath(type)) {
            float[] points = points(object);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(value(object, LINE_WIDTH, 4f));
            if (type == ObjectType.HIGHLIGHT) paint.setAlpha(105);
            paint.setStyle(Paint.Style.STROKE);
            path.rewind();
            if (points.length >= 2) {
                float startX = rect.left + points[0] * rect.width();
                float startY = rect.top + points[1] * rect.height();
                if (points.length == 2) {
                    canvas.drawPoint(startX, startY, paint);
                } else {
                    path.moveTo(startX, startY);
                    for (int i = 2; i < points.length; i += 2) {
                        path.lineTo(rect.left + points[i] * rect.width(), rect.top + points[i + 1] * rect.height());
                    }
                    if (type == ObjectType.ARROW) addArrow(path, points, rect);
                    canvas.drawPath(path, paint);
                }
            }
        } else {
            switch (type) {
                case ELLIPSE: canvas.drawOval(rect, paint); break;
                case TRIANGLE:
                case DIAMOND:
                    path.rewind();
                    path.moveTo(rect.centerX(), rect.top);
                    if (type == ObjectType.DIAMOND) {
                        path.lineTo(rect.right, rect.centerY());
                        path.lineTo(rect.centerX(), rect.bottom);
                        path.lineTo(rect.left, rect.centerY());
                    } else {
                        path.lineTo(rect.right, rect.bottom);
                        path.lineTo(rect.left, rect.bottom);
                    }
                    path.close();
                    canvas.drawPath(path, paint);
                    break;
                case TEXT:
                    if (miniature) {
                        paint.setColor(textColor);
                        float height = rect.height() * 0.08f;
                        for (int line = 1; line <= 3; line++) {
                            float top = rect.top + line * rect.height() / 5;
                            canvas.drawRect(rect.left, top, rect.right - line * rect.width() / 8,
                                    top + height, paint);
                        }
                    }
                    break;
                default: canvas.drawRoundRect(rect, 8, 8, paint);
            }
            if (hasText(type) && !miniature) drawText(canvas, object, rect, textColor);
        }
        canvas.restore();
    }

    private static void addArrow(Path path, float[] points, RectF rect) {
        int last = points.length - 2;
        float x = rect.left + points[last] * rect.width();
        float y = rect.top + points[last + 1] * rect.height();
        float dx = (points[last] - points[last - 2]) * rect.width();
        float dy = (points[last + 1] - points[last - 1]) * rect.height();
        double angle = Math.atan2(dy, dx);
        double length = Math.min(20, Math.hypot(dx, dy) / 2);
        path.moveTo((float) (x - length * Math.cos(angle - 0.5)), (float) (y - length * Math.sin(angle - 0.5)));
        path.lineTo(x, y);
        path.lineTo((float) (x - length * Math.cos(angle + 0.5)), (float) (y - length * Math.sin(angle + 0.5)));
    }

    private void drawText(Canvas canvas, BoardObject object, RectF rect, int textColor) {
        String text = value(object, TEXT, "");
        if (text.isEmpty() || rect.width() <= 4 || rect.height() <= 4) return;
        float padding = Math.min(12, Math.min(rect.width(), rect.height()) / 6);
        textPaint.setColor(textColor);
        textPaint.setTextSize(value(object, FONT_SIZE, 20f));
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint,
                        Math.max(1, (int) (rect.width() - 2 * padding)))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build();
        canvas.save();
        canvas.clipRect(rect);
        canvas.translate(rect.left + padding, rect.top + padding);
        layout.draw(canvas);
        canvas.restore();
    }

    boolean hit(BoardObject object, RectF rect, float x, float y, float tolerance) {
        PointF at = rotate(x, y, rect.centerX(), rect.centerY(), -value(object, ROTATION, 0f));
        if (isPath(object.getType())) {
            float radius = tolerance + value(object, LINE_WIDTH, 4f) / 2;
            float[] points = points(object);
            for (int i = 0; i < points.length; i += 2) {
                int next = Math.min(i + 2, points.length - 2);
                float ax = rect.left + points[i] * rect.width();
                float ay = rect.top + points[i + 1] * rect.height();
                float bx = rect.left + points[next] * rect.width();
                float by = rect.top + points[next + 1] * rect.height();
                float dx = bx - ax, dy = by - ay;
                float square = dx * dx + dy * dy;
                float t = square == 0 ? 0 : Math.max(0, Math.min(1, ((at.x - ax) * dx + (at.y - ay) * dy) / square));
                if (Math.hypot(at.x - ax - t * dx, at.y - ay - t * dy) <= radius) return true;
            }
            return false;
        }
        if (!rect.contains(at.x, at.y)) return false;
        float dx = Math.abs(at.x - rect.centerX()) / (rect.width() / 2);
        float dy = Math.abs(at.y - rect.centerY()) / (rect.height() / 2);
        switch (object.getType()) {
            case ELLIPSE: return dx * dx + dy * dy <= 1;
            case DIAMOND: return dx + dy <= 1;
            case TRIANGLE: return dx <= (at.y - rect.top) / rect.height();
            default: return true;
        }
    }

    static PointF rotate(float x, float y, float cx, float cy, float degrees) {
        double angle = Math.toRadians(degrees);
        float dx = x - cx, dy = y - cy;
        return new PointF(cx + (float) (Math.cos(angle) * dx - Math.sin(angle) * dy),
                cy + (float) (Math.sin(angle) * dx + Math.cos(angle) * dy));
    }

    private float[] points(BoardObject object) {
        String raw = value(object, PATH, "");
        return paths.computeIfAbsent(raw, value -> {
            if (value.isEmpty()) return new float[0];
            String[] tokens = value.split(",");
            float[] points = new float[tokens.length];
            for (int i = 0; i < tokens.length; i++) points[i] = Float.parseFloat(tokens[i]);
            return points;
        });
    }

    static String encodePath(List<PointF> points, RectF box, ObjectType type) {
        List<PointF> route = points;
        if (type == ObjectType.ELBOW && points.size() >= 2) {
            PointF first = points.get(0), last = points.get(points.size() - 1);
            route = new ArrayList<>();
            route.add(first);
            route.add(new PointF((first.x + last.x) / 2, first.y));
            route.add(new PointF((first.x + last.x) / 2, last.y));
            route.add(last);
        }
        StringBuilder raw = new StringBuilder();
        for (PointF point : route) {
            if (raw.length() > 0) raw.append(',');
            raw.append((point.x - box.left) / box.width()).append(',')
                    .append((point.y - box.top) / box.height());
        }
        return raw.toString();
    }
}
