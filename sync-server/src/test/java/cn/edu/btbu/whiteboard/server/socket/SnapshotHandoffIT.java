package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.CanonicalCodec;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class SnapshotHandoffIT extends BoardSocketFixture {
    @Test
    void joiningBeforeAndAfterAWriteLeadsToTheSameState() throws Exception {
        long id = rooms.createRoom().roomId();
        String room = Long.toString(id);
        InkDelta add = dot(room, PEN, 1, STROKE);
        InkDelta erase = InkDelta.erase(room, PEN, 2, List.of(STROKE));

        try (Client writer = connect(id); Client early = connect(id); Client late = connect(id)) {
            writer.joinWithSharedCodec(room, PEN);
            BoardState first = early.joinWithSharedCodec(room, ERASER);
            assertThat(first).isEqualTo(BoardState.empty(room));

            writer.sendUpdateAndExpectAck(add);
            InkDelta broadcast = early.receiveUpdate();
            assertThat(broadcast.getOpId()).isEqualTo(add.getOpId());
            first = MergeEngine.apply(first, broadcast);
            BoardState second = late.joinWithSharedCodec(room, UUID.randomUUID().toString());
            assertThat(second.getStrokes()).containsOnlyKeys(STROKE);
            assertThat(CanonicalCodec.sha256(second)).isEqualTo(CanonicalCodec.sha256(first));

            writer.sendUpdateAndExpectAck(erase);
            for (Client observer : List.of(early, late)) {
                InkDelta next = observer.receiveUpdate();
                assertThat(next.getOpId()).isEqualTo(erase.getOpId());
                BoardState merged = MergeEngine.apply(observer == early ? first : second, next);
                assertThat(merged.getVisibleStrokes()).isEmpty();
                assertThat(merged.getTombstones()).containsExactly(STROKE);
                assertThat(CanonicalCodec.sha256(merged))
                        .isEqualTo(CanonicalCodec.sha256(boards.loadSnapshot(id).orElseThrow()));
            }
            assertThat(savedCount(id)).isEqualTo(2);
        }
    }
}
