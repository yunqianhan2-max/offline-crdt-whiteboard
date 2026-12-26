package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.server.room.RoomService;
import cn.edu.btbu.whiteboard.server.room.RoomStore;
import cn.edu.btbu.whiteboard.server.store.BoardStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
public abstract class BoardSocketFixture {
    protected static final String PEN = "10000000-0000-4000-8000-000000000001";
    protected static final String ERASER = "20000000-0000-4000-8000-000000000002";
    protected static final String STROKE = "00000000-0000-4000-8000-000000000101";
    protected static final String UNSEEN = "00000000-0000-4000-8000-000000000103";
    protected static final JsonMapper json = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    private int port;
    @Autowired
    protected RoomService rooms;
    @Autowired
    protected RoomStore roomStore;
    @Autowired
    protected BoardStore boards;
    @Autowired
    protected JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("WHITEBOARD_TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("WHITEBOARD_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("WHITEBOARD_TEST_DB_PASSWORD"));
    }

    protected long createRoomOverHttp() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/rooms"))
                .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        return Long.parseLong(json.readTree(response.body()).path("roomId").asString());
    }

    // A unique valid operation fails at the last INSERT of the real MySQL transaction.
    protected AutoCloseable failLastWrite(UUID device, long counter) {
        String constraint = "ck_test_" + device.toString().replace("-", "");
        jdbc.execute("ALTER TABLE accepted_update ADD CONSTRAINT " + constraint
                + " CHECK (op_id <> '" + device + ":" + counter + "')");
        return () -> jdbc.execute("ALTER TABLE accepted_update DROP CHECK " + constraint);
    }

    protected static InkDelta dot(String room, String device, long counter, String strokeId) {
        return InkDelta.add(room, new InkStroke(strokeId, device, counter, -1, 2.5f,
                List.of(new InkPoint(500, 500))));
    }

    protected Client connect(long root) throws Exception {
        return new Client(http, boardEndpoint(), root, roomStore.accessToken(root));
    }

    protected URI boardEndpoint() {
        return URI.create("ws://127.0.0.1:" + port + "/ws/board");
    }

    protected int savedCount(long roomId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM accepted_update WHERE room_id = ?", Integer.class, roomId);
    }

    protected static JsonNode join(Client client, long roomId, String deviceId) throws Exception {
        client.send("""
                {"version":1,"type":"JOIN","roomId":"%s","deviceId":"%s"}
                """.formatted(roomId, deviceId));
        JsonNode snapshot = client.receive();
        assertThat(snapshot.path("type").asString()).isEqualTo("SNAPSHOT");
        assertThat(snapshot.path("roomId").asString()).isEqualTo(Long.toString(roomId));
        return snapshot.path("state");
    }

    protected static void expectAck(Client client, long roomId, String deviceId, long counter) throws Exception {
        assertThat(client.receive()).isEqualTo(json.readTree("""
                {"version":1,"type":"ACK","roomId":"%s","opId":"%s:%s"}
                """.formatted(roomId, deviceId, counter)));
    }

    protected static String add(long roomId, String deviceId, String strokeId, long counter) {
        return """
                {"version":1,"type":"UPDATE","roomId":"%s","opId":"%s:%s","deviceId":"%s","counter":%s,
                 "delta":{"kind":"ADD","stroke":{"strokeId":"%s","deviceId":"%s","orderCounter":%s,
                  "colorArgb":-2937041,"width":6.5,"points":[[120,180],[136,192],[145,210]]}}}
                """.formatted(roomId, deviceId, counter, deviceId, counter, strokeId, deviceId, counter);
    }

    protected static String erase(long roomId, String... targets) {
        return """
                {"version":1,"type":"UPDATE","roomId":"%s","opId":"%s:9","deviceId":"%s","counter":9,
                 "delta":{"kind":"ERASE","strokeIds":%s}}
                """.formatted(roomId, ERASER, ERASER, json.writeValueAsString(targets));
    }

    public static final class Client implements WebSocket.Listener, AutoCloseable {
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder currentMessage = new StringBuilder();
        private final WebSocket socket;

        Client(HttpClient http, URI uri, long root, String token) throws Exception {
            socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
                    .header("X-Whiteboard-Room", Long.toString(root))
                    .header("X-Whiteboard-Token", token).buildAsync(uri, this).get(5, TimeUnit.SECONDS);
        }

        public void send(String message) throws Exception {
            socket.sendText(message, true).get(5, TimeUnit.SECONDS);
        }

        private String receiveText() throws InterruptedException {
            String message = messages.poll(5, TimeUnit.SECONDS);
            assertThat(message).as("WebSocket response").isNotNull();
            return message;
        }

        public JsonNode receive() throws InterruptedException {
            return json.readTree(receiveText());
        }

        public BoardState joinWithSharedCodec(String room, String device) throws Exception {
            send(SyncMessageCodec.encodeJoin(room, device));
            SyncMessageCodec.Message response = SyncMessageCodec.decode(receiveText());
            assertThat(response.type).isEqualTo(SyncMessageCodec.Type.SNAPSHOT);
            assertThat(response.roomId).isEqualTo(room);
            return response.snapshot;
        }

        public InkDelta receiveUpdate() throws Exception {
            SyncMessageCodec.Message message = SyncMessageCodec.decode(receiveText());
            assertThat(message.type).isEqualTo(SyncMessageCodec.Type.UPDATE);
            return message.update;
        }

        public void sendUpdateAndExpectAck(InkDelta update) throws Exception {
            send(SyncMessageCodec.encodeUpdate(update));
            SyncMessageCodec.Message ack = SyncMessageCodec.decode(receiveText());
            assertThat(ack.type).isEqualTo(SyncMessageCodec.Type.ACK);
            assertThat(ack.roomId).isEqualTo(update.getRoomId());
            assertThat(ack.opId).isEqualTo(update.getOpId());
        }

        public void assertClosedWithoutResponse(Integer... expectedCodes) throws Exception {
            assertThat(expectedCodes).contains(closed.get(5, TimeUnit.SECONDS));
            assertThat(messages).isEmpty();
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
