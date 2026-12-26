package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class AckRecoveryIT extends BoardSocketFixture {
    @Test
    void losingOneAckAndResendingTheSameOperationCreatesOneRecordAndOneBroadcast() throws Exception {
        long room = rooms.createRoom().roomId();
        String original = add(room, PEN, STROKE, 7);
        try (Client peer = connect(room)) {
            join(peer, room, ERASER);
            try (Client first = connect(room)) {
                join(first, room, PEN);
                first.send(original);
                // Test receiver discards this genuine ACK before the simulated outbox gets it.
                expectAck(first, room, PEN, 7);
                assertThat(peer.receive()).isEqualTo(json.readTree(original));
            }

            try (Client retry = connect(room)) {
                JsonNode snapshot = join(retry, room, PEN);
                assertThat(snapshot.path("strokes").size()).isOne();
                retry.send(original);
                expectAck(retry, room, PEN, 7);
                assertThat(savedCount(room)).isOne();
                assertThat(jdbc.queryForList("SELECT op_id FROM accepted_update WHERE room_id = ?", String.class, room))
                        .containsExactly(PEN + ":7");

                String next = add(room, PEN, UNSEEN, 8);
                retry.send(next);
                expectAck(retry, room, PEN, 8);
                // A second broadcast for the old operation would be first in the peer's queue.
                assertThat(peer.receive()).isEqualTo(json.readTree(next));
                assertThat(savedCount(room)).isEqualTo(2);
            }
        }
    }
}
