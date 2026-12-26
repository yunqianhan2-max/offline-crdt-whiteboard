package cn.edu.btbu.whiteboard.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;

import java.util.List;

import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/** Draws the fixed logical canvas for both the editor and off-screen export. */
final class InkCanvasRenderer {
    static final int PIXEL_ERASE = 0;
    private static final PorterDuffXfermode CLEAR = new PorterDuffXfermode(PorterDuff.Mode.CLEAR);

    private InkCanvasRenderer() {}

    static void draw(Canvas canvas, Bitmap background, List<Stroke> strokes, int paperColor) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        canvas.drawColor(paperColor);
        drawBackground(canvas, background, paint);
        int layer = canvas.saveLayer(0, 0, 1000, 1000, null);
        try {
            for (Stroke stroke : strokes) {
                drawInk(canvas, paint, stroke.points(), toPath(stroke.points()), stroke.color(), stroke.width());
            }
        } finally {
            canvas.restoreToCount(layer);
        }
    }

    static void drawBackground(Canvas canvas, Bitmap background, Paint paint) {
        if (background != null) {
            RectF bounds = new RectF(0, 0, background.getWidth(), background.getHeight());
            android.graphics.Matrix fit = new android.graphics.Matrix();
            fit.setRectToRect(bounds, new RectF(0, 0, 1000, 1000), android.graphics.Matrix.ScaleToFit.CENTER);
            paint.setColor(android.graphics.Color.WHITE);
            paint.setFilterBitmap(true);
            canvas.drawBitmap(background, fit, paint);
        }
    }

    static Path toPath(List<StrokePoint> points) {
        Path path = new Path();
        path.moveTo(points.get(0).x(), points.get(0).y());
        for (int i = 1; i < points.size(); i++) {
            path.lineTo(points.get(i).x(), points.get(i).y());
        }
        return path;
    }

    static void drawInk(Canvas canvas, Paint paint, List<StrokePoint> points, Path path, int color, float width) {
        paint.setXfermode(color == PIXEL_ERASE ? CLEAR : null);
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

}
