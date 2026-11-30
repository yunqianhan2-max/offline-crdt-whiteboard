package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.CanonicalCodec;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.server.room.RoomService;
import cn.edu.btbu.whiteboard.server.store.BoardStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class BoardWebSocketIT {
    private static final String PEN = "10000000-0000-4000-8000-000000000001";
    private static final String ERASER = "20000000-0000-4000-8000-000000000002";
    private static final String STROKE = "00000000-0000-4000-8000-000000000101";
    private static final String UNSEEN = "00000000-0000-4000-8000-000000000103";
    private static final JsonMapper json = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    private int port;
    @Autowired
    private RoomService rooms;
    @Autowired
    private BoardStore boards;
    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("WHITEBOARD_TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("WHITEBOARD_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("WHITEBOARD_TEST_DB_PASSWORD"));
    }

    @Test
    void commitsBeforeAckAndForwardsOnceOnlyInTheJoinedRoom() throws Exception {
        long roomId = rooms.createRoom().roomId();
        long otherRoom = rooms.createRoom().roomId();
        String outsiderDevice = UUID.randomUUID().toString();
        try (Client pen = connect(); Client eraser = connect(); Client outsider = connect()) {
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

        try (Client reconnected = connect()) {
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
        try (Client client = connect()) {
            join(client, room, ERASER);
            client.send(erase(room, repeated));
            assertThat(client.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
            assertThat(savedCount(room)).isZero();
        }
        jdbc.batchUpdate("INSERT INTO stroke_tombstone(room_id,stroke_id) VALUES(?,?)",
                java.util.stream.IntStream.range(0, SyncMessageCodec.MAX_TOMBSTONES)
                        .mapToObj(i -> new Object[]{room, new UUID(0, i).toString()}).toList());
        try (Client client = connect()) {
            assertThat(join(client, room, ERASER).path("tombstones").size()).isEqualTo(SyncMessageCodec.MAX_TOMBSTONES);
            client.send(erase(room, UUID.randomUUID().toString()));
            assertThat(client.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
            assertThat(savedCount(room)).isZero();
        }
        try (Client client = connect()) {
            assertThat(join(client, room, PEN).path("tombstones").size()).isEqualTo(SyncMessageCodec.MAX_TOMBSTONES);
        }
    }

    @Test
    void rejectsAnOperationIdReusedForDifferentContent() throws Exception {
        long roomId = rooms.createRoom().roomId();
        try (Client pen = connect()) {
            join(pen, roomId, PEN);
            String original = add(roomId, PEN, STROKE, 7L);
            pen.send(original);
            expectAck(pen, roomId, PEN, 7L);

            pen.send(original.replace("-2937041", "0"));
            assertThat(pen.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
            assertThat(pen.messages).isEmpty();
            assertThat(savedCount(roomId)).isEqualTo(1);
            assertThat(boards.loadSnapshot(roomId).orElseThrow().getStrokes().get(STROKE).getColorArgb())
                    .isEqualTo(-2937041);
        }
    }

    @Test
    void rollsBackStrokeAndCounterAndSendsNoAckWhenTheLastWriteFails() throws Exception {
        long roomId = rooms.createRoom().roomId();
        String device = UUID.randomUUID().toString();
        String constraint = "ck_test_" + device.replace("-", "");
        jdbc.execute("ALTER TABLE accepted_update ADD CONSTRAINT " + constraint
                + " CHECK (op_id <> '" + device + ":7')");
        try (Client pen = connect()) {
            join(pen, roomId, device);
            pen.send(add(roomId, device, STROKE, 7L));
            assertThat(pen.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1011);
            assertThat(pen.messages).isEmpty();
            assertThat(savedCount(roomId)).isZero();
            assertThat(boards.loadSnapshot(roomId)).contains(BoardState.empty(Long.toString(roomId)));
        } finally {
            jdbc.execute("ALTER TABLE accepted_update DROP CHECK " + constraint);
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

        try (Client b = connect()) {
            BoardState boardB = b.joinWithSharedCodec(room, ERASER);
            BoardState boardA;
            try (Client a = connect()) {
                boardA = a.joinWithSharedCodec(room, PEN);
                a.sendUpdateAndExpectAck(first);
                boardA = MergeEngine.apply(boardA, first);
                boardB = MergeEngine.apply(boardB, b.receiveUpdate());
            }

            boardA = MergeEngine.apply(boardA, offline);
            b.sendUpdateAndExpectAck(online);
            b.sendUpdateAndExpectAck(erase);
            boardB = MergeEngine.apply(MergeEngine.apply(boardB, online), erase);
            try (Client rejoined = connect()) {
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

    private static InkDelta dot(String room, String device, long counter, String strokeId) {
        return InkDelta.add(room, new InkStroke(strokeId, device, counter, -1, 2.5f,
                List.of(new InkPoint(500, 500))));
    }

    private Client connect() throws Exception {
        return new Client(http, URI.create("ws://127.0.0.1:" + port + "/ws/board"));
    }

    private int savedCount(long roomId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM accepted_update WHERE room_id = ?", Integer.class, roomId);
    }

    private static JsonNode join(Client client, long roomId, String deviceId) throws Exception {
        client.send("""
                {"version":1,"type":"JOIN","roomId":"%s","deviceId":"%s"}
                """.formatted(roomId, deviceId));
        JsonNode snapshot = client.receive();
        assertThat(snapshot.path("type").asString()).isEqualTo("SNAPSHOT");
        assertThat(snapshot.path("roomId").asString()).isEqualTo(Long.toString(roomId));
        return snapshot.path("state");
    }

    private static void expectAck(Client client, long roomId, String deviceId, long counter) throws Exception {
        assertThat(client.receive()).isEqualTo(json.readTree("""
                {"version":1,"type":"ACK","roomId":"%s","opId":"%s:%s"}
                """.formatted(roomId, deviceId, counter)));
    }

    private static String add(long roomId, String deviceId, String strokeId, long counter) {
        return """
                {"version":1,"type":"UPDATE","roomId":"%s","opId":"%s:%s","deviceId":"%s","counter":%s,
                 "delta":{"kind":"ADD","stroke":{"strokeId":"%s","deviceId":"%s","orderCounter":%s,
                  "colorArgb":-2937041,"width":6.5,"points":[[120,180],[136,192],[145,210]]}}}
                """.formatted(roomId, deviceId, counter, deviceId, counter, strokeId, deviceId, counter);
    }

    private static String erase(long roomId, String... targets) {
        return """
                {"version":1,"type":"UPDATE","roomId":"%s","opId":"%s:9","deviceId":"%s","counter":9,
                 "delta":{"kind":"ERASE","strokeIds":%s}}
                """.formatted(roomId, ERASER, ERASER, json.writeValueAsString(targets));
    }

    private static final class Client implements WebSocket.Listener, AutoCloseable {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder currentMessage = new StringBuilder();
        private final WebSocket socket;

        Client(HttpClient http, URI uri) throws Exception {
            socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5)).buildAsync(uri, this)
                    .get(5, TimeUnit.SECONDS);
        }

        void send(String message) throws Exception {
            socket.sendText(message, true).get(5, TimeUnit.SECONDS);
        }

        private String receiveText() throws InterruptedException {
            String message = messages.poll(5, TimeUnit.SECONDS);
            assertThat(message).as("WebSocket response").isNotNull();
            return message;
        }

        JsonNode receive() throws InterruptedException {
            return json.readTree(receiveText());
        }

        BoardState joinWithSharedCodec(String room, String device) throws Exception {
            send(SyncMessageCodec.encodeJoin(room, device));
            SyncMessageCodec.Message response = SyncMessageCodec.decode(receiveText());
            assertThat(response.type).isEqualTo(SyncMessageCodec.Type.SNAPSHOT);
            assertThat(response.roomId).isEqualTo(room);
            return response.snapshot;
        }

        InkDelta receiveUpdate() throws Exception {
            SyncMessageCodec.Message message = SyncMessageCodec.decode(receiveText());
            assertThat(message.type).isEqualTo(SyncMessageCodec.Type.UPDATE);
            return message.update;
        }

        void sendUpdateAndExpectAck(InkDelta update) throws Exception {
            send(SyncMessageCodec.encodeUpdate(update));
            SyncMessageCodec.Message ack = SyncMessageCodec.decode(receiveText());
            assertThat(ack.type).isEqualTo(SyncMessageCodec.Type.ACK);
            assertThat(ack.roomId).isEqualTo(update.getRoomId());
            assertThat(ack.opId).isEqualTo(update.getOpId());
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            currentMessage.append(data);
            if (last) {
                messages.add(currentMessage.toString());
                currentMessage.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.completeExceptionally(error);
        }

        @Override
        public void close() {
            socket.abort();
        }
    }
}
