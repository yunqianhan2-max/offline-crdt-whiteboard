package cn.edu.btbu.whiteboard.data.model;

/**
 * ACK 消息（服务 → 手机）：“这条我持久化了”。
 *
 * <p>按冻结协议 {@code docs/protocol.md}，ACK 形如
 * {@code {"version":1,"type":"ACK","roomId":"42","opId":"10000000-...:7"}}，
 * <b>只有 roomId + opId</b>，没有内容校验值；客户端只按这两项匹配删除待发记录。</p>
 *
 * <p>{@code payloadHash} 保留为<b>可选</b>：协议将来若带回校验值就传进来比对，
 * 不带时用两参构造，不做校验（避免安卓单方面要求多余字段、把合法 ACK 拒掉）。</p>
 */
public final class AckMessage {

    private final String roomId;
    private final String opId;
    private final String payloadHash;

    /** 协议文档里的 ACK：只有 roomId + opId。 */
    public AckMessage(String roomId, String opId) {
        this(roomId, opId, null);
    }

    /** 带可选内容校验值的 ACK；{@code payloadHash} 允许为 null。 */
    public AckMessage(String roomId, String opId, String payloadHash) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 roomId");
        }
        if (opId == null || opId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 opId");
        }
        this.roomId = roomId;
        this.opId = opId;
        this.payloadHash = (payloadHash == null || payloadHash.isEmpty()) ? null : payloadHash;
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    /** 可选的内容校验值；协议当前版本不带该字段，返回 null。 */
    public String payloadHash() {
        return payloadHash;
    }

    @Override
    public String toString() {
        String hash = payloadHash == null
                ? "none"
                : payloadHash.substring(0, Math.min(8, payloadHash.length()));
        return "AckMessage{room='" + roomId + "', opId='" + opId + "', hash=" + hash + '}';
    }
}
