package cn.edu.btbu.whiteboard.data.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import cn.edu.btbu.whiteboard.data.PayloadHashFunction;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/**
 * <b>临时</b>摘要实现，只给内存联调占位。
 *
 * <p>它把字段按固定顺序拼成字符串再算 SHA-256，<b>不是</b>方案要求的 CanonicalCodec
 * 规范字节，字段序与 {@code crdt-core} 也还没对齐。真实联调（尤其 ACK 校验）必须换成
 * {@code crdt-core} 提供的实现，否则会出现“同一笔迹两端算出不同 hash”的典型故障。</p>
 *
 * <p>不要把这个类带进正式分支的业务路径——它只是为了画布能先跑。</p>
 */
public final class PreviewPayloadHasher implements PayloadHashFunction {

    @Override
    public String hash(BoardUpdate update) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("room=").append(update.roomId())
                .append("|op=").append(update.opId())
                .append("|counter=").append(update.counter())
                .append("|type=").append(update.type().wireName());
        if (update.type() == cn.edu.btbu.whiteboard.data.model.OpType.ADD) {
            Stroke stroke = update.stroke();
            sb.append("|color=").append(stroke.color())
                    .append("|width=").append(Float.toString(stroke.width()))
                    .append("|points=");
            for (StrokePoint point : stroke.points()) {
                sb.append(Float.toString(point.x()))
                        .append(',').append(Float.toString(point.y()))
                        .append(',').append(Float.toString(point.pressure()))
                        .append(';');
            }
        } else {
            sb.append("|erased=");
            for (String id : update.erasedStrokeIds()) {
                sb.append(id).append(';');
            }
        }
        return sha256Hex(sb.toString());
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }
}
