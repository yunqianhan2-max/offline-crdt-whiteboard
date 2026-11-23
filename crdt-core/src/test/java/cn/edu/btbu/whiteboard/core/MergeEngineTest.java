package cn.edu.btbu.whiteboard.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class MergeEngineTest {
    private static final String ROOM = "42";
    private static final String A = "10000000-0000-4000-8000-000000000001";
    private static final String B = "f0000000-0000-4000-8000-000000000002";
    private static final String RED_ID = "00000000-0000-4000-8000-000000000101";
    private static final String BLUE_ID = "00000000-0000-4000-8000-000000000102";
    private static final String UNKNOWN_ID = "00000000-0000-4000-8000-000000000103";
    private static final List<InkPoint> CROSSING = Arrays.asList(
            new InkPoint(100, 100), new InkPoint(200, 200));

    private final InkStroke red = new InkStroke(RED_ID, A, 7, 0xffff0000, 3, CROSSING);
    private final InkStroke blue = new InkStroke(BLUE_ID, B, 7, 0xff0000ff, 5, CROSSING);
    private final InkDelta addRed = InkDelta.add(ROOM, red);
    private final InkDelta addBlue = InkDelta.add(ROOM, blue);
    private final InkDelta erase = InkDelta.erase(ROOM, B, 9, Arrays.asList(RED_ID, UNKNOWN_ID));

    private BoardState replay(InkDelta... deltas) {
        BoardState state = BoardState.empty(ROOM);
        for (InkDelta delta : deltas) {
            state = MergeEngine.apply(state, delta);
        }
        return state;
    }

    @Test
    public void stateMergeIsCommutative() {
        BoardState a = replay(addRed, erase);
        BoardState b = replay(addBlue, addRed);
        assertEquals(MergeEngine.merge(a, b), MergeEngine.merge(b, a));
    }

    @Test
    public void stateMergeIsAssociative() {
        BoardState a = replay(addRed);
        BoardState b = replay(addBlue);
        BoardState c = replay(erase);
        assertEquals(MergeEngine.merge(MergeEngine.merge(a, b), c),
                MergeEngine.merge(a, MergeEngine.merge(b, c)));
    }

    @Test
    public void stateMergeAndDeltaReplayAreIdempotent() {
        BoardState first = replay(erase, addBlue, addRed);
        assertEquals(first, MergeEngine.merge(first, first));
        assertEquals(first, MergeEngine.apply(first, erase));
        // 模拟反序列化后重新实例化的同一条笔迹。
        InkStroke redCopy = new InkStroke(RED_ID, A, 7, 0xffff0000, 3, new ArrayList<>(CROSSING));
        assertEquals(first, MergeEngine.apply(first, InkDelta.add(ROOM, redCopy)));
    }

    @Test
    public void eraseBeforeAddSurvivesLateDeliveryAndReplay() {
        BoardState early = replay(erase);
        assertEquals(2, early.getTombstones().size());
        assertTrue(early.getStrokes().isEmpty());
        assertEquals(9, early.getMaxSeenCounter());

        BoardState finalState = MergeEngine.apply(early, addRed);
        assertEquals(red, finalState.getStrokes().get(RED_ID));
        assertTrue(finalState.getVisibleStrokes().isEmpty());
        assertEquals(finalState, replay(addRed, erase, addRed, erase));
        assertEquals(9, finalState.getMaxSeenCounter());
    }

    @Test
    public void rejoinPreservesOfflineInkAndAnEraseFromTheServer() {
        BoardState offline = replay(addBlue, addRed);
        BoardState snapshot = MergeEngine.fromSnapshot(ROOM, Collections.singletonList(red),
                Collections.singleton(RED_ID), 15);
        BoardState joined = MergeEngine.merge(offline, snapshot);
        assertEquals(2, joined.getStrokes().size());
        assertEquals(Collections.singletonList(blue), joined.getVisibleStrokes());
        assertEquals(15, joined.getMaxSeenCounter());
        assertEquals(joined, MergeEngine.merge(joined, snapshot));
        assertEquals(joined, MergeEngine.apply(joined, addRed));
    }

    @Test
    public void oppositeArrivalOrdersGiveTheSameTopStroke() {
        BoardState a = replay(addBlue, addRed);
        BoardState b = replay(addRed, addBlue);
        assertEquals(Arrays.asList(red, blue), a.getVisibleStrokes());
        assertEquals(a.getVisibleStrokes(), b.getVisibleStrokes());
    }

    @Test
    public void countersSortNumericallyAndStrokeIdBreaksAnyRemainingTie() {
        InkStroke two = new InkStroke(BLUE_ID, B, 2, 0, 1, CROSSING);
        InkStroke ten = new InkStroke(RED_ID, A, 10, 0, 1, CROSSING);
        assertTrue(StrokeDrawOrder.INSTANCE.compare(two, ten) < 0);
        InkStroke tied = new InkStroke(BLUE_ID, A, 7, 0, 1, CROSSING);
        assertTrue(StrokeDrawOrder.INSTANCE.compare(red, tied) < 0);
        assertTrue(StrokeDrawOrder.INSTANCE.compare(blue, tied) > 0);
    }

    @Test
    public void conflictOnErasedStrokeRejectsTheEntireMerge() {
        BoardState original = replay(addRed, erase);
        InkStroke different = new InkStroke(RED_ID, A, 7, 0xffff0000, 3,
                Arrays.asList(new InkPoint(200, 200), new InkPoint(100, 100)));
        BoardState incoming = replay(addBlue, InkDelta.add(ROOM, different));
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.merge(original, incoming));
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.merge(incoming, original));
        assertThrows(IllegalArgumentException.class,
                () -> MergeEngine.apply(original, InkDelta.add(ROOM, different)));
        assertEquals(Collections.singletonMap(RED_ID, red), original.getStrokes());
        assertEquals(9, original.getMaxSeenCounter());
    }

    @Test
    public void snapshotValidatesDuplicateIdsAndItsAdvertisedCounter() {
        BoardState state = MergeEngine.fromSnapshot(ROOM, Arrays.asList(red, red),
                Arrays.asList(RED_ID, RED_ID), 11);
        assertEquals(1, state.getStrokes().size());
        assertEquals(Collections.singleton(RED_ID), state.getTombstones());
        InkStroke recolored = new InkStroke(RED_ID, A, 7, 0, 3, CROSSING);
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.fromSnapshot(
                ROOM, Arrays.asList(red, recolored), Collections.emptyList(), 11));
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.fromSnapshot(
                ROOM, Collections.singletonList(red), Collections.emptyList(), 6));
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.fromSnapshot(
                ROOM, Collections.emptyList(), Collections.emptyList(), -1));
    }

    @Test
    public void counterAdvancesPastBothDeviceAndRoomWithoutOverflow() {
        assertEquals(1, BoardState.empty(ROOM).nextCounter(0));
        BoardState state = replay(erase, addRed);
        assertEquals(10, state.nextCounter(2));
        assertEquals(41, state.nextCounter(40));
        assertEquals(A + ":7", addRed.getOpId());
        assertEquals(B + ":9", erase.getOpId());
        assertThrows(ArithmeticException.class, () -> state.nextCounter(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> state.nextCounter(-1));
    }

    @Test
    public void rejectsDeltaAndSnapshotFromADifferentRoom() {
        BoardState other = BoardState.empty("43");
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.apply(other, addRed));
        assertThrows(IllegalArgumentException.class, () -> MergeEngine.merge(other, replay(erase)));
        assertTrue(other.getStrokes().isEmpty());
    }

    @Test
    public void publishedStateDoesNotChangeWithItsInputs() {
        List<InkPoint> points = new ArrayList<>(CROSSING);
        InkStroke stroke = new InkStroke(RED_ID, A, 7, 0, 1, points);
        List<String> ids = new ArrayList<>(Collections.singleton(RED_ID));
        InkDelta delta = InkDelta.erase(ROOM, A, 8, ids);
        List<InkStroke> payload = new ArrayList<>(Collections.singleton(stroke));
        BoardState state = MergeEngine.fromSnapshot(ROOM, payload, ids, 8);
        points.clear();
        ids.clear();
        payload.clear();
        assertEquals(CROSSING, stroke.getPoints());
        assertEquals(Collections.singleton(RED_ID), delta.getErasedStrokeIds());
        assertEquals(Collections.singleton(RED_ID), state.getTombstones());
        assertEquals(stroke, state.getStrokes().get(RED_ID));
        assertThrows(UnsupportedOperationException.class, () -> state.getStrokes().clear());
        assertThrows(UnsupportedOperationException.class, () -> stroke.getPoints().clear());
    }

    @Test
    public void pointStrokesAndCanvasEdgesAreValidButInvalidInputIsRejected() {
        InkPoint corner = new InkPoint(0, 1000);
        InkStroke dot = new InkStroke(RED_ID, A, 1, -1, 0.5f, Collections.singletonList(corner));
        assertEquals(Collections.singletonList(dot), replay(InkDelta.add(ROOM, dot)).getVisibleStrokes());
        assertThrows(IllegalArgumentException.class, () -> new InkPoint(1001, 0));
        assertThrows(IllegalArgumentException.class, () -> new InkPoint(0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new InkStroke(RED_ID, A, 0, -1, 1, CROSSING));
        assertThrows(IllegalArgumentException.class,
                () -> new InkStroke(RED_ID, A, 1, -1, Float.NaN, CROSSING));
        assertThrows(IllegalArgumentException.class,
                () -> new InkStroke(RED_ID, A, 1, -1, Float.POSITIVE_INFINITY, CROSSING));
        assertThrows(IllegalArgumentException.class,
                () -> new InkStroke(RED_ID, A, 1, -1, 1, Collections.emptyList()));
        assertThrows(IllegalArgumentException.class,
                () -> InkDelta.erase(ROOM, A, 1, Collections.emptyList()));
        assertThrows(IllegalArgumentException.class,
                () -> InkDelta.erase(ROOM, A, 1, Collections.singleton("bad-id")));
    }
}
