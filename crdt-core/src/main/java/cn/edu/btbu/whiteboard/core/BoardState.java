package cn.edu.btbu.whiteboard.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 单个房间的不可变快照，保留被擦除的笔迹和暂未见过原笔迹的擦除标记。 */
public final class BoardState {
    private final String roomId;
    private final Map<String, InkStroke> strokes;
    private final Set<String> tombstones;
    private final long maxSeenCounter;

    // 仅由 empty 和 MergeEngine 构造。调用方交出集合所有权，发布后不得再写入。
    BoardState(String roomId, Map<String, InkStroke> ownedStrokes,
               Set<String> ownedTombstones, long maxSeenCounter) {
        this.roomId = BoardIds.room(roomId);
        this.strokes = Collections.unmodifiableMap(ownedStrokes);
        this.tombstones = Collections.unmodifiableSet(ownedTombstones);
        this.maxSeenCounter = maxSeenCounter;
    }

    public static BoardState empty(String roomId) {
        return new BoardState(roomId, Collections.<String, InkStroke>emptyMap(),
                Collections.<String>emptySet(), 0);
    }

    public String getRoomId() {
        return roomId;
    }

    public Map<String, InkStroke> getStrokes() {
        return strokes;
    }

    public Set<String> getTombstones() {
        return tombstones;
    }

    public long getMaxSeenCounter() {
        return maxSeenCounter;
    }

    /** 在本地事务中读取全设备上限，计算下一次操作的计数，再与笔迹、待发记录一起持久化。 */
    public long nextCounter(long deviceMaxSeenCounter) {
        if (deviceMaxSeenCounter < 0) {
            throw new IllegalArgumentException("deviceMaxSeenCounter cannot be negative");
        }
        long current = Math.max(deviceMaxSeenCounter, maxSeenCounter);
        if (current == Long.MAX_VALUE) {
            throw new ArithmeticException("Logical counter exhausted");
        }
        return current + 1;
    }

    /** 返回供画布从底到顶依次绘制的笔迹。 */
    public List<InkStroke> getVisibleStrokes() {
        List<InkStroke> visible = new ArrayList<>();
        for (InkStroke stroke : strokes.values()) {
            if (!tombstones.contains(stroke.getStrokeId())) {
                visible.add(stroke);
            }
        }
        Collections.sort(visible, StrokeDrawOrder.INSTANCE);
        return Collections.unmodifiableList(visible);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BoardState)) {
            return false;
        }
        BoardState board = (BoardState) other;
        return roomId.equals(board.roomId)
                && maxSeenCounter == board.maxSeenCounter
                && strokes.equals(board.strokes)
                && tombstones.equals(board.tombstones);
    }

    @Override
    public int hashCode() {
        return Objects.hash(roomId, strokes, tombstones, maxSeenCounter);
    }
}
