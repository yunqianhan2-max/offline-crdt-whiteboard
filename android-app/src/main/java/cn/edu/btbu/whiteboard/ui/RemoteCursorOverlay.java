package cn.edu.btbu.whiteboard.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;

import java.util.Collections;
import java.util.List;

import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.RoomPresence;

/** Drawn in the same logical coordinates as the active page. */
final class RemoteCursorOverlay {
    static final long FADE_AFTER = 3_000;
    private static final int[] COLORS = {0xff6448b7, 0xff177452, 0xff285d9f, 0xff9d4763, 0xff946019, 0xff176d7f};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private List<RoomPresenceSession.Member> members = Collections.emptyList();
    private String page;

    static int color(String id) { return COLORS[Math.floorMod(id.hashCode(), COLORS.length)]; }

    List<RoomPresenceSession.Member> members() { return members; }

    void update(String page, List<RoomPresenceSession.Member> members) {
        this.page = page;
        this.members = members;
    }

    void draw(Canvas canvas, RoomObjectLayer objects, float unit) {
        long now = SystemClock.elapsedRealtime();
        for (RoomPresenceSession.Member member : members) {
            RoomPresence peer = member.state();
            if (!peer.pageId.equals(page) || now - member.receivedAt() >= RoomPresenceSession.CURSOR_TTL) continue;
            if (objects != null) objects.drawPeerSelection(canvas, peer, color(peer.id));
            if (peer.x < 0) continue;
            drawPreview(canvas, peer);
            canvas.save();
            canvas.translate(peer.x, peer.y);
            canvas.scale(unit, unit);
            drawCursor(canvas, peer.nickname, color(peer.id), now - member.movedAt() < FADE_AFTER ? 255 : 85);
            canvas.restore();
        }
    }

    private void drawPreview(Canvas canvas, RoomPresence peer) {
        if (peer.points.isEmpty()) return;
        paint.setColor(peer.inkColor);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(peer.inkWidth);
        InkPoint first = peer.points.get(0);
        if (peer.points.size() == 1) {
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(first.getX(), first.getY(), peer.inkWidth / 2, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            path.rewind();
            path.moveTo(first.getX(), first.getY());
            for (int i = 1; i < peer.points.size(); i++) {
                InkPoint point = peer.points.get(i);
                path.lineTo(point.getX(), point.getY());
            }
            canvas.drawPath(path, paint);
        }
    }

    void drawCursor(Canvas canvas, String name, int color, int alpha) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        paint.setAlpha(alpha);
        path.rewind();
        path.moveTo(0, 0);
        path.lineTo(4, 17);
        path.lineTo(8, 10);
        path.lineTo(16, 9);
        path.close();
        canvas.drawPath(path, paint);
        paint.setTextSize(12);
        if (name.codePointCount(0, name.length()) > 10) name = name.substring(0, name.offsetByCodePoints(0, 10)) + "…";
        float labelWidth = paint.measureText(name);
        canvas.drawRoundRect(9, 13, 23 + labelWidth, 34, 8, 8, paint);
        paint.setColor(Color.WHITE);
        paint.setAlpha(alpha);
        canvas.drawText(name, 16, 27, paint);
    }
}
