package cn.edu.btbu.whiteboard.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ObjectMergeTest {
    private static final String ROOM = "42";
    private static final String OBJECT = "00000000-0000-4000-8000-000000000001";
    private static final String A = "a0000000-0000-4000-8000-000000000001";
    private static final String B = "b0000000-0000-4000-8000-000000000002";

    @Test
    public void replicasMergeConcurrentTextColorAndWholePositions() {
        ObjectBoardState created = replay(create());
        ObjectProperty.Position movedByA = new ObjectProperty.Position(-2500f, 2000f);
        ObjectProperty.Position movedByB = new ObjectProperty.Position(3050f, -4100f);
        ObjectBoardState left = MergeEngine.apply(created, update(2, A, ObjectProperty.COLOR, 0xff7766c9));
        left = MergeEngine.apply(left, update(3, A, ObjectProperty.POSITION, movedByA));
        ObjectBoardState right = MergeEngine.apply(created, update(2, B, ObjectProperty.TEXT, "协作计划"));
        right = MergeEngine.apply(right, update(3, B, ObjectProperty.POSITION, movedByB));

        ObjectBoardState merged = MergeEngine.merge(left, right);
        BoardObject note = merged.getVisibleObjects().get(0);
        assertEquals(ObjectType.STICKY_NOTE, note.getType());
        assertEquals(A, note.getCreationVersion().getDeviceId());
        assertEquals(Integer.valueOf(0xff7766c9), note.get(ObjectProperty.COLOR));
        assertEquals("协作计划", note.get(ObjectProperty.TEXT));
        assertEquals(movedByB, note.get(ObjectProperty.POSITION));
        assertEquals(new VersionStamp(3, B), note.getProperties().get(ObjectProperty.POSITION).getVersion());
        assertEquals(merged, MergeEngine.merge(right, left));
        assertEquals(merged, MergeEngine.merge(merged, merged));
    }

    @Test
    public void anUpdateBeforeCreationIsHiddenAndSurvivesReplicaMerge() {
        ObjectDelta create = create();
        ObjectDelta edit = update(2, B, ObjectProperty.TEXT, "先收到更新");
        ObjectBoardState partial = replay(edit);

        assertTrue(partial.getVisibleObjects().isEmpty());
        assertEquals("先收到更新", partial.getObjects().get(OBJECT).get(ObjectProperty.TEXT));
        ObjectBoardState complete = MergeEngine.merge(partial, replay(create));
        assertEquals(replay(create, edit), complete);
        assertEquals(complete, replay(edit, edit, create, create));
    }

    @Test
    public void concurrentDeletionWinsInAnyArrivalOrderAndAdvancesTheClock() {
        ObjectDelta create = create();
        ObjectDelta delete = ObjectDelta.delete(ROOM, OBJECT, new VersionStamp(2, A));
        ObjectDelta edit = update(3, B, ObjectProperty.TEXT, "稍后抵达的编辑");
        ObjectBoardState expected = replay(create, delete, edit);
        assertTrue(expected.getObjects().isEmpty());
        assertEquals(Collections.singleton(OBJECT), expected.getTombstones());
        assertEquals(3, expected.getMaxSeenCounter());

        for (int seed = 0; seed < 12; seed++) {
            List<ObjectDelta> operations = new ArrayList<>(Arrays.asList(create, delete, edit, edit));
            Collections.shuffle(operations, new Random(seed));
            assertEquals(expected, replay(operations.toArray(new ObjectDelta[0])));
        }
        ObjectBoardState deleted = replay(delete);
        ObjectBoardState edited = replay(edit, create);
        assertEquals(expected, MergeEngine.merge(deleted, edited));
        assertEquals(expected, MergeEngine.merge(edited, deleted));
    }

    @Test
    public void rejectsInvalidGeometryAndPropertyTypes() {
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectProperty.Position(Float.NaN, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectProperty.Position(ObjectProperty.WORLD_LIMIT * 2f, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectProperty.Size(0f, 10f));
        assertThrows(IllegalArgumentException.class,
                () -> ObjectDelta.update(ROOM, OBJECT, new VersionStamp(2, A),
                        Collections.singletonMap(ObjectProperty.TEXT, 42)));
    }

    @Test
    public void rejectsUpdatesFromAnotherRoomAndConflictingRetries() {
        ObjectDelta first = update(2, A, ObjectProperty.TEXT, "原始操作");
        ObjectDelta conflicting = update(2, A, ObjectProperty.TEXT, "重复版本的新内容");
        ObjectBoardState state = replay(create(), first);
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.apply(state, conflicting));
        assertThrows(IllegalArgumentException.class,
                () -> MergeEngine.apply(ObjectBoardState.empty("other-room"), first));
    }

    private static ObjectDelta create() {
        Map<ObjectProperty<?>, Object> values = new HashMap<>();
        values.put(ObjectProperty.POSITION, new ObjectProperty.Position(0f, 0f));
        values.put(ObjectProperty.SIZE, new ObjectProperty.Size(120f, 100f));
        values.put(ObjectProperty.TEXT, "项目规划");
        return ObjectDelta.create(ROOM, OBJECT, new VersionStamp(1, A), ObjectType.STICKY_NOTE, values);
    }

    private static <T> ObjectDelta update(long counter, String device, ObjectProperty<T> property, T value) {
        return ObjectDelta.update(ROOM, OBJECT, new VersionStamp(counter, device),
                Collections.singletonMap(property, value));
    }

    private static ObjectBoardState replay(ObjectDelta... deltas) {
        ObjectBoardState state = ObjectBoardState.empty(ROOM);
        for (ObjectDelta delta : deltas) {
            state = MergeEngine.apply(state, delta);
        }
        return state;
    }
}
