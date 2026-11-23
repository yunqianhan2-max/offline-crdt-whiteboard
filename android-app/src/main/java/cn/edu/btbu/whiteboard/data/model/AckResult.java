package cn.edu.btbu.whiteboard.data.model;

/**
 * 处理 ACK 的结果。
 *
 * <p>ACK 只做一件事：核对 roomId + opId + payloadHash 后，把该操作从 Outbox 合入已确认。
 * <b>绝不重新生成 opId</b>。</p>
 */
public enum AckResult {

    /** 核对通过，已在同一事务内合入已确认并清掉待发。 */
    CONFIRMED,

    /** 重复 ACK：Outbox 里已经查不到这条（之前确认过），幂等返回。 */
    DUPLICATE,

    /** Outbox 里没有这条待发操作，也没确认过——可能来自旧 epoch 的迟到消息。 */
    NOT_PENDING,

    /** payloadHash 与服务端带回的不一致：说明规范编码跑偏，必须告警，不能静默确认。 */
    HASH_MISMATCH,

    /** ACK 的 roomId 与当前房间不符：切房后的旧回调，直接丢弃。 */
    ROOM_MISMATCH,

    /**
     * 本机落库失败：ACK 没能写进已确认表。
     * 待发保留，同步层应停会话重拉快照，绝不能当作已确认（T12）。
     */
    STORAGE_FAILED
}
