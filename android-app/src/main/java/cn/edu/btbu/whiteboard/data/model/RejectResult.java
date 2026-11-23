package cn.edu.btbu.whiteboard.data.model;

/**
 * 处理 REJECT 的结果。
 *
 * <p>REJECT 是<b>永久拒绝</b>（{@code retryable=false}）：操作移出 Outbox、移入失败草稿，
 * 不参与同步、不进共享画布、不进摘要；后续合法操作照常继续（T11）。</p>
 */
public enum RejectResult {

    /** 已移入失败草稿并清掉待发。 */
    DRAFTED,

    /** 重复 REJECT：该操作已在草稿里或已确认，幂等返回。 */
    DUPLICATE,

    /** Outbox 里没有这条待发操作。 */
    NOT_PENDING,

    /** roomId 不符：旧会话的迟到消息，丢弃。 */
    ROOM_MISMATCH,

    /** 本机落库失败：草稿没写成，待发仍保留，同步层应停会话后重试（不能当成已进草稿）。 */
    STORAGE_FAILED
}
