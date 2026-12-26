package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class RoomSyncIT extends BoardSocketFixture {
    @Test
    void peersSeeOnlyCommittedAddsAndErasesInTheirOwnRoom() throws Exception {
        long room = createRoomOverHttp();
        long otherRoom = createRoomOverHttp();
        UUID writer = UUID.randomUUID();
        String device = writer.toString();
        String elsewhere = UUID.randomUUID().toString();
        try (Client peer = connect(room); Client outsider = connect(otherRoom); Client failing = connect(room)) {
            join(peer, room, ERASER);
            join(outsider, otherRoom, elsewhere);
            join(failing, room, device);
            try (AutoCloseable failure = failLastWrite(writer, 1)) {
                failing.send(add(room, device, UNSEEN, 1));
                failing.assertClosedWithoutResponse(1011);
                assertThat(savedCount(room)).isZero();
            }
            try (Client pen = connect(room)) {
                assertThat(join(pen, room, device).path("strokes").size()).isZero();
                String accepted = add(room, device, STROKE, 2);
                pen.send(accepted);
                expectAck(pen, room, device, 2);
                // The first peer frame is the committed stroke. A failed broadcast would appear first.
                assertThat(peer.receive()).isEqualTo(json.readTree(accepted));

                String erased = erase(room, STROKE);
                peer.send(erased);
                expectAck(peer, room, ERASER, 9);
                assertThat(pen.receive()).isEqualTo(json.readTree(erased));
                BoardState state = boards.loadSnapshot(room).orElseThrow();
                assertThat(state.getStrokes()).containsOnlyKeys(STROKE);
                assertThat(state.getTombstones()).containsExactly(STROKE);
                assertThat(state.getVisibleStrokes()).isEmpty();
                assertThat(savedCount(room)).isEqualTo(2);
                // A fresh JOIN is a barrier on the outsider's connection after both broadcasts.
                assertThat(join(outsider, otherRoom, elsewhere).path("strokes").size()).isZero();
                assertThat(savedCount(otherRoom)).isZero();
            }
        }
    }
}
