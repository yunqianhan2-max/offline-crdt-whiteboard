package cn.edu.btbu.whiteboard.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 与 v1 笔迹快照并存的单房间对象状态。删除标记永久保留。 */
public final class ObjectBoardState {
    private static final Comparator<BoardObject> DRAW_ORDER = Comparator
            .comparingInt(ObjectBoardState::layer)
            .thenComparing(BoardObject::getCreationVersion)
            .thenComparing(BoardObject::getObjectId);

    private final String roomId;
    private final Map<String, BoardObject> objects;
    private final Set<String> tombstones;
    private final long maxSeenCounter;

    // MergeEngine 交出集合所有权，发布后不再修改。
    ObjectBoardState(String roomId, Map<String, BoardObject> objects, Set<String> tombstones,
                     long maxSeenCounter) {
        this.roomId = BoardIds.room(roomId);
        this.objects = Collections.unmodifiableMap(objects);
        this.tombstones = Collections.unmodifiableSet(tombstones);
        this.maxSeenCounter = maxSeenCounter;
    }

    public static ObjectBoardState empty(String roomId) {
        return new ObjectBoardState(roomId, Collections.emptyMap(), Collections.emptySet(), 0);
    }

    public String getRoomId() {
        return roomId;
    }

    /** 包含乱序收到的属性，供其他副本完整合并。 */
    public Map<String, BoardObject> getObjects() {
        return objects;
    }

    public Set<String> getTombstones() {
        return tombstones;
    }

    public long getMaxSeenCounter() {
        return maxSeenCounter;
    }

    public List<BoardObject> getVisibleObjects() {
        List<BoardObject> visible = new ArrayList<>();
        for (BoardObject object : objects.values()) {
            if (object.isCreated() && !Boolean.FALSE.equals(object.get(ObjectProperty.VISIBLE))) {
                visible.add(object);
            }
        }
        visible.sort(DRAW_ORDER);
        return Collections.unmodifiableList(visible);
    }

    private static int layer(BoardObject object) {
        Integer value = object.get(ObjectProperty.Z_ORDER);
        return value == null ? 0 : value;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ObjectBoardState)) {
            return false;
        }
        ObjectBoardState board = (ObjectBoardState) other;
        return roomId.equals(board.roomId) && maxSeenCounter == board.maxSeenCounter
                && objects.equals(board.objects) && tombstones.equals(board.tombstones);
    }

    @Override
    public int hashCode() {
        return Objects.hash(roomId, objects, tombstones, maxSeenCounter);
    }
}
