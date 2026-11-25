package cn.edu.btbu.whiteboard.data.model;

/** ACK v1 的业务字段。同步层校验消息版本和类型后，把这两个字段交给仓库。 */
public final class AckMessage {

    private final String roomId;
    private final String opId;

    public AckMessage(String roomId, String opId) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 roomId");
        }
        if (opId == null || opId.isEmpty()) {
            throw new IllegalArgumentException("ACK 必须带 opId");
        }
        this.roomId = roomId;
        this.opId = opId;
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    @Override
    public String toString() {
        return "AckMessage{room='" + roomId + "', opId='" + opId + "'}";
    }
}
