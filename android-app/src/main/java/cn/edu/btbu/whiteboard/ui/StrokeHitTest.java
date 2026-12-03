package cn.edu.btbu.whiteboard.ui;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

final class StrokeHitTest {
    private StrokeHitTest() {
    }

    static Set<String> hitIds(List<Stroke> strokes, List<StrokePoint> trail, float radius) {
        Set<String> hits = new LinkedHashSet<>();
        if (trail.isEmpty()) {
            return hits;
        }
        for (Stroke stroke : strokes) {
            if (stroke.color() != LocalInkView.PIXEL_ERASE && hitsStroke(stroke.points(), trail, radius + stroke.width() / 2.0)) {
                hits.add(stroke.strokeId());
            }
        }
        return hits;
    }

    private static boolean hitsStroke(
            List<StrokePoint> ink, List<StrokePoint> trail, double reach) {
        StrokePoint inkStart = ink.get(0);
        for (StrokePoint inkEnd : ink) {
            StrokePoint trailStart = trail.get(0);
            for (StrokePoint trailEnd : trail) {
                if (segmentsTouch(inkStart, inkEnd, trailStart, trailEnd, reach)) {
                    return true;
                }
                trailStart = trailEnd;
            }
            inkStart = inkEnd;
        }
        return false;
    }

    // 单点视为零长度线段。平行或重叠时，检查端点到另一条线段的距离。
    private static boolean segmentsTouch(
            StrokePoint a, StrokePoint b, StrokePoint c, StrokePoint d, double reach) {
        if (Math.max(a.x(), b.x()) + reach < Math.min(c.x(), d.x())
                || Math.max(c.x(), d.x()) + reach < Math.min(a.x(), b.x())
                || Math.max(a.y(), b.y()) + reach < Math.min(c.y(), d.y())
                || Math.max(c.y(), d.y()) + reach < Math.min(a.y(), b.y())) {
            return false;
        }
        double abX = (double) b.x() - a.x();
        double abY = (double) b.y() - a.y();
        double cdX = (double) d.x() - c.x();
        double cdY = (double) d.y() - c.y();
        double determinant = abX * cdY - abY * cdX;
        if (determinant != 0) {
            double acX = (double) c.x() - a.x();
            double acY = (double) c.y() - a.y();
            double t = (acX * cdY - acY * cdX) / determinant;
            double u = (acX * abY - acY * abX) / determinant;
            if (t >= 0 && t <= 1 && u >= 0 && u <= 1) {
                return true;
            }
        }
        double reachSquared = reach * reach;
        return distanceSquared(a, c, d) <= reachSquared
                || distanceSquared(b, c, d) <= reachSquared
                || distanceSquared(c, a, b) <= reachSquared
                || distanceSquared(d, a, b) <= reachSquared;
    }

    private static double distanceSquared(StrokePoint point, StrokePoint start, StrokePoint end) {
        double dx = (double) end.x() - start.x();
        double dy = (double) end.y() - start.y();
        double px = (double) point.x() - start.x();
        double py = (double) point.y() - start.y();
        double lengthSquared = dx * dx + dy * dy;
        double projection = lengthSquared == 0 ? 0
                : Math.max(0, Math.min(1, (px * dx + py * dy) / lengthSquared));
        double offsetX = px - projection * dx;
        double offsetY = py - projection * dy;
        return offsetX * offsetX + offsetY * offsetY;
    }
}
