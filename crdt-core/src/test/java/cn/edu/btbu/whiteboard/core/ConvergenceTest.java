package cn.edu.btbu.whiteboard.core;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.Assert.assertEquals;

@RunWith(Parameterized.class)
public class ConvergenceTest {
    private static final String ROOM = "42";
    private static final String[] DEVICES = {
            "10000000-0000-4000-8000-000000000001", "20000000-0000-4000-8000-000000000002"
    };

    @Parameterized.Parameters(name = "seed={0}")
    public static Iterable<Long> seeds() {
        return Arrays.asList(0L, 1L, 42L, 314159L, 20261127L, 987654321L);
    }

    @Parameterized.Parameter
    public long seed;

    @Test
    public void partialSnapshotsAndDuplicateUpdatesConvergeWithSequentialReplay() {
        Random random = new Random(seed);
        List<InkDelta> history = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            String strokeId = new UUID(0, i + 1).toString();
            String device = DEVICES[i % 2];
            // 两台离线设备可以使用相同的逻辑计数。
            long counter = i / 2 + 1;
            InkPoint point = new InkPoint(random.nextInt(1001), random.nextInt(1001));
            InkStroke stroke = new InkStroke(strokeId, device, counter, -1, 2.5f,
                    Collections.singletonList(point));
            history.add(InkDelta.add(ROOM, stroke));
        }
        for (int i = 0; i < 24; i += 3) {
            history.add(InkDelta.erase(ROOM, DEVICES[1], 13 + i / 3,
                    Collections.singletonList(history.get(i).getStroke().getStrokeId())));
        }
        BoardState expected = replay(history);
        assertEquals(16, expected.getVisibleStrokes().size());

        Collections.shuffle(history, random);
        int split = 1 + random.nextInt(history.size() - 1);
        List<InkDelta> local = history.subList(0, split);
        List<InkDelta> remote = history.subList(split, history.size());
        BoardState offline = replay(local);
        BoardState snapshot = replay(remote);
        String snapshotFrame = SyncMessageCodec.encodeSnapshot(snapshot);

        // 有些操作仅由快照补齐；其余操作重复投递，允许旧快照晚于增量到达。
        List<String> frames = new ArrayList<>();
        frames.add(snapshotFrame);
        frames.add(snapshotFrame);
        for (int i = 0; i < history.size(); i += 2) {
            String update = SyncMessageCodec.encodeUpdate(history.get(i));
            frames.add(update);
            frames.add(update);
        }
        Collections.shuffle(frames, random);
        BoardState actual = offline;
        for (String frame : frames) {
            SyncMessageCodec.Message message = SyncMessageCodec.decode(frame);
            actual = message.type == SyncMessageCodec.Type.SNAPSHOT
                    ? MergeEngine.merge(actual, message.snapshot) : MergeEngine.apply(actual, message.update);
        }
        assertEquals(expected, actual);
        assertEquals(expected.getVisibleStrokes(), actual.getVisibleStrokes());
        assertEquals(CanonicalCodec.sha256(expected), CanonicalCodec.sha256(actual));
        assertEquals(actual, MergeEngine.merge(snapshot, offline));
    }

    private static BoardState replay(List<InkDelta> operations) {
        BoardState state = BoardState.empty(ROOM);
        for (InkDelta delta : operations) {
            state = MergeEngine.apply(state, delta);
        }
        return state;
    }
}
