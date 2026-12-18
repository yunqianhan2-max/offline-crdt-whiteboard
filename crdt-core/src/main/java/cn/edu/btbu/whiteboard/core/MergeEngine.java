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
        requireSameRoom(local.getRoomId(), delta.getRoomId());
        Collection<InkStroke> additions = delta.getKind() == InkDelta.Kind.ADD
                ? Collections.singletonList(delta.getStroke())
                : Collections.<InkStroke>emptyList();
        return union(local, additions, delta.getErasedStrokeIds(), delta.getCounter());
    }

    public static BoardState merge(BoardState local, BoardState incoming) {
        requireSameRoom(local.getRoomId(), incoming.getRoomId());
        return union(local, incoming.getStrokes().values(), incoming.getTombstones(),
                incoming.getMaxSeenCounter());
    }

    public static ObjectBoardState apply(ObjectBoardState local, ObjectDelta delta) {
        return applyObjects(local, Collections.singletonList(delta));
    }

    public static ObjectBoardState applyObjects(ObjectBoardState local, Collection<ObjectDelta> deltas) {
        if (deltas.isEmpty()) return local;
        Map<String, BoardObject> objects = new HashMap<>(local.getObjects());
        Set<String> tombstones = new HashSet<>(local.getTombstones());
        long counter = local.getMaxSeenCounter();
        for (ObjectDelta delta : deltas) {
            requireSameRoom(local.getRoomId(), delta.getRoomId());
            String id = delta.getObjectId();
            counter = Math.max(counter, delta.getVersion().getCounter());
            if (delta.getKind() == ObjectDelta.Kind.DELETE_OBJECT) {
                tombstones.add(id);
                objects.remove(id);
            } else if (!tombstones.contains(id)) {
                objects.merge(id, BoardObject.fromDelta(delta), BoardObject::merge);
            }
        }
        return new ObjectBoardState(local.getRoomId(), objects, tombstones, counter);
    }

    public static ObjectBoardState merge(ObjectBoardState local, ObjectBoardState incoming) {
        requireSameRoom(local.getRoomId(), incoming.getRoomId());
        return unionObjects(local, incoming.getObjects(), incoming.getTombstones(),
                incoming.getMaxSeenCounter());
    }

    private static ObjectBoardState unionObjects(ObjectBoardState local, Map<String, BoardObject> changes,
                                                Set<String> deletions, long incomingCounter) {
        Set<String> tombstones = new HashSet<>(local.getTombstones());
        tombstones.addAll(deletions);
        Map<String, BoardObject> objects = new HashMap<>(local.getObjects());
        deletions.forEach(objects::remove);
        changes.forEach((id, object) -> {
            if (!tombstones.contains(id)) {
                objects.merge(id, object, BoardObject::merge);
            }
        });
        return new ObjectBoardState(local.getRoomId(), objects, tombstones,
                Math.max(local.getMaxSeenCounter(), incomingCounter));
    }

    private static void requireSameRoom(String localRoom, String incomingRoom) {
        if (!localRoom.equals(incomingRoom)) {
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
