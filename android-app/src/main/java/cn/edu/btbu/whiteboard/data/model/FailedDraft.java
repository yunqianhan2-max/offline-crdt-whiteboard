package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 失败草稿：被服务端永久拒绝（REJECT）的操作及原因。
 *
 * <p>只“留个念想”（方案 p3）：<b>不进共享画布、不进同步、不进状态摘要</b>，
 * 只在单独入口预览。原操作内容不许被改写——用户改完要用<b>新 opId</b> 重新提交。</p>
 */
public final class FailedDraft {

    private final String roomId;
    private final String opId;
    private final long counter;
    private final OpType type;
    private final Stroke stroke;
    private final List<String> erasedStrokeIds;
    private final String code;
    private final String reason;
    private final long failedAtMillis;

    public FailedDraft(String roomId,
                       String opId,
                       long counter,
                       OpType type,
                       Stroke stroke,
                       List<String> erasedStrokeIds,
                       String code,
                       String reason,
                       long failedAtMillis) {
        this.roomId = roomId;
        this.opId = opId;
        this.counter = counter;
        this.type = type;
        this.stroke = stroke;
        this.erasedStrokeIds = Collections.unmodifiableList(new ArrayList<>(
                erasedStrokeIds == null ? Collections.emptyList() : erasedStrokeIds));
        this.code = code;
        this.reason = reason;
        this.failedAtMillis = failedAtMillis;
    }

    /** 从原操作 + 拒绝原因生成草稿，内容原样保留。 */
    public static FailedDraft of(BoardUpdate update, String code, String reason, long failedAtMillis) {
        return new FailedDraft(
                update.roomId(),
                update.opId(),
                update.counter(),
                update.type(),
                update.stroke(),
                update.erasedStrokeIds(),
                code,
                reason,
                failedAtMillis);
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    public long counter() {
        return counter;
    }

    public OpType type() {
        return type;
    }

    /** ADD 草稿的原始笔迹，可用来画缩略图；ERASE 草稿为 null。 */
    public Stroke stroke() {
        return stroke;
    }

    /** ERASE 草稿被拒的编号；ADD 草稿为空列表。 */
    public List<String> erasedStrokeIds() {
        return erasedStrokeIds;
    }

    /** 服务端错误码，如 {@code INVALID_COORDINATE} / {@code ROOM_FULL}。 */
    public String code() {
        return code;
    }

    /** 可读原因，直接展示给用户。 */
    public String reason() {
        return reason;
    }

    public long failedAtMillis() {
        return failedAtMillis;
    }

    @Override
    public String toString() {
        return "FailedDraft{opId='" + opId + "', type=" + type + ", code='" + code + "', reason='" + reason + "'}";
    }
}
