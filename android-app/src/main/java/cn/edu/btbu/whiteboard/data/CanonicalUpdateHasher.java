package cn.edu.btbu.whiteboard.data;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/** 以共享协议编码的 UPDATE 作为待发记录的摘要输入。 */
public final class CanonicalUpdateHasher implements PayloadHashFunction {
    @Override
    public String hash(BoardUpdate update) {
        String json = SyncMessageCodec.encodeUpdate(toDelta(update));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(json.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                hex.append(Character.forDigit((value >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(value & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256", e);
        }
    }

    static StrokePoint wirePoint(StrokePoint point) {
        return new StrokePoint(wireCoordinate(point.x()), wireCoordinate(point.y()), point.pressure());
    }

    private static int wireCoordinate(float coordinate) {
        return Math.max(0, Math.min(InkPoint.CANVAS_SIZE, Math.round(coordinate)));
    }

    private static InkDelta toDelta(BoardUpdate update) {
        if (update.type() == OpType.ADD) {
            Stroke stroke = update.stroke();
            List<InkPoint> points = new ArrayList<>(stroke.pointCount());
            for (StrokePoint point : stroke.points()) {
                points.add(new InkPoint(wireCoordinate(point.x()), wireCoordinate(point.y())));
            }
            return InkDelta.add(update.roomId(), new InkStroke(stroke.strokeId(), stroke.deviceId(),
                    stroke.counter(), stroke.color(), stroke.width(), points));
        }
        String deviceId = update.opId().substring(0, update.opId().indexOf(':'));
        return InkDelta.erase(update.roomId(), deviceId, update.counter(), update.erasedStrokeIds());
    }
}
