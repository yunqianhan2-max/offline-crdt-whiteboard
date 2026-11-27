package cn.edu.btbu.whiteboard.sync;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.data.PayloadHashFunction;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/**
 * 张14 配套 · 规范摘要适配器：把仓库里的操作交给 {@code crdt-core} 的
 * {@link SyncMessageCodec} 编码，再对规范字节算 SHA-256。
 *
 * <p>这样 {@code payloadHash} 的算法与韩云倩的共享编解码一致，
 * 不再依赖 {@code data.memory.PreviewPayloadHasher} 那个临时实现。
 * 即使当前协议 ACK 不要求带校验值，本地待发记录里的摘要也应该是可复现的。</p>
 */
public final class CrdtPayloadHasher implements PayloadHashFunction {

    @Override
    public String hash(BoardUpdate update) {
        String canonical = SyncMessageCodec.encodeUpdate(toDelta(update));
        return sha256Hex(canonical);
    }

    private static InkDelta toDelta(BoardUpdate update) {
        if (update.type() == OpType.ADD) {
            return InkDelta.add(update.roomId(), toInkStroke(update.stroke()));
        }
        return InkDelta.erase(update.roomId(), deviceIdOf(update.opId()), update.counter(),
                update.erasedStrokeIds());
    }

    private static InkStroke toInkStroke(Stroke stroke) {
        List<InkPoint> points = new ArrayList<>(stroke.points().size());
        for (StrokePoint point : stroke.points()) {
            points.add(new InkPoint(toCanvasCoordinate(point.x()), toCanvasCoordinate(point.y())));
        }
        return new InkStroke(stroke.strokeId(), stroke.deviceId(), stroke.counter(),
                stroke.color(), stroke.width(), points);
    }

    /** 逻辑画布 0–1000 整数，四舍五入并夹边界（与协议一致）。 */
    private static int toCanvasCoordinate(float value) {
        int rounded = Math.round(value);
        return Math.max(0, Math.min(InkPoint.CANVAS_SIZE, rounded));
    }

    private static String deviceIdOf(String opId) {
        int separator = opId.indexOf(':');
        if (separator <= 0) {
            throw new IllegalArgumentException("opId 不是「设备:计数」格式: " + opId);
        }
        return opId.substring(0, separator);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }
}
