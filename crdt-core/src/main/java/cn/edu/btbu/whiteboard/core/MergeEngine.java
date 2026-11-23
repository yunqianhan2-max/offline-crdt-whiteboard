package cn.edu.btbu.whiteboard.core;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 手机和服务器共用同一套合并规则。所有入口均返回新状态或抛错，输入状态可继续使用。 */
public final class MergeEngine {
    private MergeEngine() {
    }

    public static BoardState fromSnapshot(String roomId, Collection<InkStroke> strokes,
                                          Collection<String> tombstones, long maxSeenCounter) {
        return union(BoardState.empty(roomId), strokes, tombstones, maxSeenCounter);
    }

    public static BoardState apply(BoardState local, InkDelta delta) {
        requireSameRoom(local, delta.getRoomId());
        Collection<InkStroke> additions = delta.getKind() == InkDelta.Kind.ADD
                ? Collections.singletonList(delta.getStroke())
                : Collections.<InkStroke>emptyList();
        return union(local, additions, delta.getErasedStrokeIds(), delta.getCounter());
    }

    public static BoardState merge(BoardState local, BoardState incoming) {
        requireSameRoom(local, incoming.getRoomId());
        return union(local, incoming.getStrokes().values(), incoming.getTombstones(),
                incoming.getMaxSeenCounter());
    }

    private static void requireSameRoom(BoardState local, String incomingRoom) {
        if (!local.getRoomId().equals(incomingRoom)) {
            throw new IllegalArgumentException("Cannot merge data from another room");
        }
    }

    private static BoardState union(BoardState local, Collection<InkStroke> additions,
                                    Collection<String> erasures, long incomingCounter) {
        if (incomingCounter < 0) {
            throw new IllegalArgumentException("maxSeenCounter cannot be negative");
        }
        Map<String, InkStroke> strokes = new HashMap<>(local.getStrokes());
        for (InkStroke stroke : additions) {
            if (stroke.getOrderCounter() > incomingCounter) {
                throw new IllegalArgumentException("Snapshot counter is below a stroke counter");
            }
            String id = stroke.getStrokeId();
            InkStroke existing = strokes.get(id);
            if (existing == null) {
                strokes.put(id, stroke);
            } else if (!existing.equals(stroke)) {
                throw new IllegalArgumentException("Conflicting payloads for strokeId " + id);
            }
        }
        Set<String> tombstones = new HashSet<>(local.getTombstones());
        for (String id : erasures) {
            tombstones.add(BoardIds.uuid(id, "strokeId"));
        }
        return new BoardState(local.getRoomId(), strokes, tombstones,
                Math.max(local.getMaxSeenCounter(), incomingCounter));
    }
}
