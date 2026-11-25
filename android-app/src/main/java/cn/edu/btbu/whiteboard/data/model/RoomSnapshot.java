package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 服务端 SNAPSHOT 消息的载荷（方案 p6）：已确认笔迹 + 全部墓碑 + 已见最大计数 + 协议版本。
 *
 * <p>接收侧先按 {@link #byteSize()} 校验 ≤ 16 MiB 再落库；
 * <b>落库成功后才把房间置为 initialized</b>，中途失败绝不算“加入完成”。</p>
 */
public final class RoomSnapshot {

    private final String roomId;
    private final int protocolVersion;
    private final List<Stroke> strokes;
    private final Set<String> erasedStrokeIds;
    private final long maxSeenCounter;
    private final long byteSize;

    public RoomSnapshot(String roomId,
                        int protocolVersion,
                        List<Stroke> strokes,
                        Set<String> erasedStrokeIds,
                        long maxSeenCounter,
                        long byteSize) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("roomId 不能为空");
        }
        if (protocolVersion <= 0) {
            throw new IllegalArgumentException("protocolVersion 必须是正整数: " + protocolVersion);
        }
        if (maxSeenCounter < 0L) {
            throw new IllegalArgumentException("maxSeenCounter 不能为负数: " + maxSeenCounter);
        }
        if (byteSize < 0L) {
            throw new IllegalArgumentException("byteSize 不能为负数: " + byteSize);
        }
        this.roomId = roomId;
        this.protocolVersion = protocolVersion;
        this.strokes = Collections.unmodifiableList(new ArrayList<>(
                strokes == null ? Collections.emptyList() : strokes));
        this.erasedStrokeIds = Collections.unmodifiableSet(new LinkedHashSet<>(
                erasedStrokeIds == null ? Collections.emptySet() : erasedStrokeIds));
        this.maxSeenCounter = maxSeenCounter;
        this.byteSize = byteSize;
    }

    public String roomId() {
        return roomId;
    }

    public int protocolVersion() {
        return protocolVersion;
    }

    public List<Stroke> strokes() {
        return strokes;
    }

    public Set<String> erasedStrokeIds() {
        return erasedStrokeIds;
    }

    public long maxSeenCounter() {
        return maxSeenCounter;
    }

    /** 收到的原始字节数，用于 16 MiB 上限校验。 */
    public long byteSize() {
        return byteSize;
    }
}
