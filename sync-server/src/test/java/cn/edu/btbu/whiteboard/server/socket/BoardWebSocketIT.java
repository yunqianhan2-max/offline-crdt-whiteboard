package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.CanonicalCodec;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class BoardWebSocketIT extends BoardSocketFixture {
    @Test
    void rejectsSocketsWithoutACredentialAndCrossRoomJoins() throws Exception {
        long room = createRoomOverHttp();
        long other = createRoomOverHttp();
        var http = java.net.http.HttpClient.newHttpClient();
        var failed = org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.ExecutionException.class,
                () -> http.newWebSocketBuilder().buildAsync(boardEndpoint(), new java.net.http.WebSocket.Listener() {})
                        .get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertThat(failed.getCause()).isInstanceOfSatisfying(java.net.http.WebSocketHandshakeException.class,
                failure -> assertThat(failure.getResponse().statusCode()).isEqualTo(401));
        try (Client client = connect(room)) {
            client.send(SyncMessageCodec.encodeJoin(Long.toString(other), PEN));
            client.assertClosedWithoutResponse(1008);
        }
    }

    @Test
    void commitsBeforeAckAndForwardsOnceOnlyInTheJoinedRoom() throws Exception {
        long roomId = rooms.createRoom().roomId();
        long otherRoom = rooms.createRoom().roomId();
        String outsiderDevice = UUID.randomUUID().toString();
        try (Client pen = connect(roomId); Client eraser = connect(roomId); Client outsider = connect(otherRoom)) {
            assertThat(join(pen, roomId, PEN).path("strokes").size()).isZero();
            join(eraser, roomId, ERASER);
            join(outsider, otherRoom, outsiderDevice);

            eraser.send(erase(roomId, STROKE, UNSEEN));
            expectAck(eraser, roomId, ERASER, 9L);
            assertThat(pen.receive().path("opId").asString()).isEqualTo(ERASER + ":9");
            assertThat(boards.loadSnapshot(roomId).orElseThrow().getTombstones())
                    .containsExactlyInAnyOrder(STROKE, UNSEEN);

            // The ERASE set is the same even with a different order and a repeated target.
            eraser.send(erase(roomId, UNSEEN, STROKE, UNSEEN));
            expectAck(eraser, roomId, ERASER, 9L);

            String add = add(roomId, PEN, STROKE, 7L);
            pen.send(add);
            expectAck(pen, roomId, PEN, 7L);
            assertThat(eraser.receive()).isEqualTo(json.readTree(add));
            BoardState stored = boards.loadSnapshot(roomId).orElseThrow();
            assertThat(stored.getStrokes()).containsOnlyKeys(STROKE);
            assertThat(stored.getVisibleStrokes()).isEmpty();
            assertThat(stored.getMaxSeenCounter()).isEqualTo(9L);
            assertThat(savedCount(roomId)).isEqualTo(2);

            outsider.send(add(otherRoom, outsiderDevice, STROKE, 1L));
            expectAck(outsider, otherRoom, outsiderDevice, 1L);
        }

        try (Client reconnected = connect(roomId)) {
            JsonNode snapshot = join(reconnected, roomId, PEN);
            assertThat(snapshot.path("strokes").get(0).path("strokeId").asString()).isEqualTo(STROKE);
            assertThat(snapshot.path("tombstones").size()).isEqualTo(2);
            assertThat(snapshot.path("maxSeenCounter").longValue()).isEqualTo(9L);
            reconnected.send(add(roomId, PEN, STROKE, 7L).replace("6.5", "6.500"));
            expectAck(reconnected, roomId, PEN, 7L);
            assertThat(savedCount(roomId)).isEqualTo(2);
        }
    }

    @Test
    void rejectsOversizedErasesAndKeepsAFullRoomJoinable() throws Exception {
        long room = rooms.createRoom().roomId();
        String[] repeated = java.util.Collections.nCopies(SyncMessageCodec.MAX_ERASE_IDS + 1, STROKE)
                .toArray(String[]::new);
        try (Client client = connect(room)) {
            join(client, room, ERASER);
            client.send(erase(room, repeated));
            client.assertClosedWithoutResponse(1008);
            assertThat(savedCount(room)).isZero();
        }
        jdbc.batchUpdate("INSERT INTO stroke_tombstone(room_id,stroke_id) VALUES(?,?)",
                java.util.stream.IntStream.range(0, SyncMessageCodec.MAX_TOMBSTONES)
                        .mapToObj(i -> new Object[]{room, new UUID(0, i).toString()}).toList());
        try (Client client = connect(room)) {
            assertThat(join(client, room, ERASER).path("tombstones").size()).isEqualTo(SyncMessageCodec.MAX_TOMBSTONES);
            client.send(erase(room, UUID.randomUUID().toString()));
            client.assertClosedWithoutResponse(1008);
            assertThat(savedCount(room)).isZero();
        }
        try (Client client = connect(room)) {
            assertThat(join(client, room, PEN).path("tombstones").size()).isEqualTo(SyncMessageCodec.MAX_TOMBSTONES);
        }
    }

    @Test
    void rejectsAnOperationIdReusedForDifferentContent() throws Exception {
        long roomId = rooms.createRoom().roomId();
        try (Client pen = connect(roomId)) {
            join(pen, roomId, PEN);
            String original = add(roomId, PEN, STROKE, 7L);
            pen.send(original);
            expectAck(pen, roomId, PEN, 7L);

            pen.send(original.replace("-2937041", "0"));
            pen.assertClosedWithoutResponse(1008);
            assertThat(savedCount(roomId)).isEqualTo(1);
            assertThat(boards.loadSnapshot(roomId).orElseThrow().getStrokes().get(STROKE).getColorArgb())
                    .isEqualTo(-2937041);
        }
    }

    @Test
    void rollsBackStrokeAndCounterAndSendsNoAckWhenTheLastWriteFails() throws Exception {
        long roomId = rooms.createRoom().roomId();
        UUID device = UUID.randomUUID();
        try (AutoCloseable failure = failLastWrite(device, 7); Client pen = connect(roomId)) {
            join(pen, roomId, device.toString());
            pen.send(add(roomId, device.toString(), STROKE, 7));
            pen.assertClosedWithoutResponse(1011);
            assertThat(savedCount(roomId)).isZero();
            assertThat(boards.loadSnapshot(roomId)).contains(BoardState.empty(Long.toString(roomId)));
        }
    }

    @Test
    void sharedCodecPeersConvergeAfterOfflineInkAndAnOnlineErase() throws Exception {
        long id = rooms.createRoom().roomId();
        String room = Long.toString(id);
        InkDelta first = dot(room, PEN, 1, STROKE);
        InkDelta offline = dot(room, PEN, 2, UNSEEN);
        InkDelta online = dot(room, ERASER, 2, UUID.randomUUID().toString());
        InkDelta erase = InkDelta.erase(room, ERASER, 3, List.of(STROKE));

        try (Client b = connect(id)) {
            BoardState boardB = b.joinWithSharedCodec(room, ERASER);
            BoardState boardA;
            try (Client a = connect(id)) {
                boardA = a.joinWithSharedCodec(room, PEN);
                a.sendUpdateAndExpectAck(first);
                boardA = MergeEngine.apply(boardA, first);
                boardB = MergeEngine.apply(boardB, b.receiveUpdate());
            }

            boardA = MergeEngine.apply(boardA, offline);
            b.sendUpdateAndExpectAck(online);
            b.sendUpdateAndExpectAck(erase);
            boardB = MergeEngine.apply(MergeEngine.apply(boardB, online), erase);
            try (Client rejoined = connect(id)) {
                boardA = MergeEngine.merge(boardA, rejoined.joinWithSharedCodec(room, PEN));
                rejoined.sendUpdateAndExpectAck(offline);
                boardB = MergeEngine.apply(boardB, b.receiveUpdate());
                rejoined.sendUpdateAndExpectAck(first);
            }
            assertThat(boardA.getVisibleStrokes()).containsExactly(offline.getStroke(), online.getStroke());
            assertThat(boardA.getTombstones()).containsExactly(STROKE);
            String digest = CanonicalCodec.sha256(boardA);
            assertThat(CanonicalCodec.sha256(boardB)).isEqualTo(digest);
            assertThat(CanonicalCodec.sha256(boards.loadSnapshot(id).orElseThrow())).isEqualTo(digest);
            assertThat(savedCount(id)).isEqualTo(4);
        }
    }
}
