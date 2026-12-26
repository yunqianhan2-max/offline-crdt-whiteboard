package cn.edu.btbu.whiteboard.server.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.server.socket.BoardSocketFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class TransactionRollbackIT extends BoardSocketFixture {
    @Test
    void lastWriteFailureLeavesNoStrokeCounterOrAckAndTheSameOperationCanBeRetried() throws Exception {
        long room = rooms.createRoom().roomId();
        UUID writer = UUID.randomUUID();
        String device = writer.toString();
        String original = add(room, device, STROKE, 7);
        try (Client peer = connect(room)) {
            join(peer, room, ERASER);
            try (AutoCloseable failure = failLastWrite(writer, 7); Client pen = connect(room)) {
                join(pen, room, device);
                pen.send(original);
                pen.assertClosedWithoutResponse(1011);
            }
            assertThat(boards.loadSnapshot(room)).contains(BoardState.empty(Long.toString(room)));
            assertThat(savedCount(room)).isZero();

            try (Client retry = connect(room)) {
                join(retry, room, device);
                retry.send(original);
                expectAck(retry, room, device, 7);
                assertThat(peer.receive()).isEqualTo(json.readTree(original));
                assertThat(join(peer, room, ERASER).path("maxSeenCounter").longValue()).isEqualTo(7);
                assertThat(savedCount(room)).isOne();
            }
        }
    }

    @Test
    void outOfRangePointsAndFramesOneByteOverTheLimitLeaveTheRoomReadyForAValidWrite() throws Exception {
        long room = rooms.createRoom().roomId();
        String valid = add(room, PEN, STROKE, 7);
        String invalidPoint = valid.replace("[120,180]", "[1001,180]");
        int padding = SyncMessageCodec.MAX_UPDATE_BYTES + 1 - valid.getBytes(StandardCharsets.UTF_8).length;
        String oversized = valid + " ".repeat(padding);
        assertThat(oversized.getBytes(StandardCharsets.UTF_8)).hasSize(SyncMessageCodec.MAX_UPDATE_BYTES + 1);

        try (Client peer = connect(room)) {
            join(peer, room, ERASER);
            try (Client pen = connect(room)) {
                join(pen, room, PEN);
                pen.send(invalidPoint);
                pen.assertClosedWithoutResponse(1008);
            }
            try (Client pen = connect(room)) {
                join(pen, room, PEN);
                pen.send(oversized);
                pen.assertClosedWithoutResponse(1008, 1009);
            }
            assertThat(boards.loadSnapshot(room)).contains(BoardState.empty(Long.toString(room)));
            assertThat(savedCount(room)).isZero();
            try (Client pen = connect(room)) {
                join(pen, room, PEN);
                pen.send(valid);
                expectAck(pen, room, PEN, 7);
                assertThat(peer.receive()).isEqualTo(json.readTree(valid));
                assertThat(savedCount(room)).isOne();
            }
        }
    }
}
