package cn.edu.btbu.whiteboard.data.model;

/**
 * REJECT 消息（服务 → 手机）：<b>永久</b>拒绝，带 {@code retryable=false}。
 *
 * <p>与 ERROR 的区别要背牢：ERROR 是临时故障（退避重试、不改 ID 不改内容），
 * REJECT 是语义性拒绝（进失败草稿、停止自动重试、不阻塞后续操作）。</p>
 */
public final class RejectMessage {

    private final String roomId;
    private final String opId;
    private final String code;
    private final String reason;
    private final boolean retryable;

    public RejectMessage(String roomId, String opId, String code, String reason, boolean retryable) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("REJECT 必须带 roomId");
        }
        if (opId == null || opId.isEmpty()) {
            throw new IllegalArgumentException("REJECT 必须带 opId");
        }
        this.roomId = roomId;
        this.opId = opId;
        this.code = code == null ? "" : code;
        this.reason = reason == null ? "" : reason;
        this.retryable = retryable;
    }

    /** 协议里 REJECT 恒为不可重试；保留该字段只为在日志里识别对端违约。 */
    public static RejectMessage permanent(String roomId, String opId, String code, String reason) {
        return new RejectMessage(roomId, opId, code, reason, false);
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    public String code() {
        return code;
    }

    public String reason() {
        return reason;
    }

    /** 正常应为 false；若收到 true 说明服务端违约，仍按草稿处理并告警。 */
    public boolean retryable() {
        return retryable;
    }

    @Override
    public String toString() {
        return "RejectMessage{opId='" + opId + "', code='" + code + "', reason='" + reason
                + "', retryable=" + retryable + '}';
    }
}
