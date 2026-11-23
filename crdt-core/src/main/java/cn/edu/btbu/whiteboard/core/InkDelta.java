package cn.edu.btbu.whiteboard.core;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** 一次 UPDATE。重发时保留原设备、计数和操作内容。 */
public final class InkDelta {
    public enum Kind { ADD, ERASE }

    private final String roomId;
    private final Kind kind;
    private final String deviceId;
    private final long counter;
    private final InkStroke stroke;
    private final Set<String> erasedStrokeIds;

    private InkDelta(String roomId, Kind kind, String deviceId, long counter,
                     InkStroke stroke, Set<String> erasedStrokeIds) {
        this.roomId = BoardIds.room(roomId);
        this.kind = kind;
        this.deviceId = BoardIds.uuid(deviceId, "deviceId");
        if (counter <= 0) {
            throw new IllegalArgumentException("counter must be positive");
        }
        this.counter = counter;
        this.stroke = stroke;
        this.erasedStrokeIds = Collections.unmodifiableSet(erasedStrokeIds);
    }

    public static InkDelta add(String roomId, InkStroke stroke) {
        if (stroke == null) {
            throw new IllegalArgumentException("An add must contain a stroke");
        }
        return new InkDelta(roomId, Kind.ADD, stroke.getDeviceId(), stroke.getOrderCounter(),
                stroke, Collections.<String>emptySet());
    }

    public static InkDelta erase(String roomId, String deviceId, long counter,
                                Collection<String> strokeIds) {
        if (strokeIds == null || strokeIds.isEmpty()) {
            throw new IllegalArgumentException("An erase must name at least one stroke");
        }
        Set<String> ids = new HashSet<>();
        for (String id : strokeIds) {
            ids.add(BoardIds.uuid(id, "strokeId"));
        }
        return new InkDelta(roomId, Kind.ERASE, deviceId, counter, null, ids);
    }

    public String getRoomId() {
        return roomId;
    }

    public Kind getKind() {
        return kind;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public long getCounter() {
        return counter;
    }

    public String getOpId() {
        return deviceId + ":" + counter;
    }

    /** ADD 的完整笔迹。ERASE 返回 null。 */
    public InkStroke getStroke() {
        return stroke;
    }

    public Set<String> getErasedStrokeIds() {
        return erasedStrokeIds;
    }
}
