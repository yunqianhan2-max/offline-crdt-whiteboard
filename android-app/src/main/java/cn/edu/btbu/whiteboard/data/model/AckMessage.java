package cn.edu.btbu.whiteboard.data.model;

/**
 * ACK 消息（服务 → 手机）：“这条我持久化了”。
 *
 * <p>客户端只做一件事：核对 roomId + opId + payloadHash 三项全部匹配，
 * 才在同一事务里“合入已确认 + 删除 Outbox”。任何一项不匹配都不许静默确认。</p>
 */
public final class AckMessage {

    private final String roomId;
    private final String opId;
    private final String payloadHash;

    public AckMessage(String roomId, String opId, String payloadHash) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 roomId");
        }
        if (opId == null || opId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 opId");
        }
        if (payloadHash == null || payloadHash.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 payloadHash");
        }
        this.roomId = roomId;
        this.opId = opId;
        this.payloadHash = payloadHash;
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    public String payloadHash() {
        return payloadHash;
    }

    @Override
    public String toString() {
        return "AckMessage{room='" + roomId + "', opId='" + opId + "', hash="
                + payloadHash.substring(0, Math.min(8, payloadHash.length())) + '}';
    }
}
