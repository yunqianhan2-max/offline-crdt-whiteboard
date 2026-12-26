package cn.edu.btbu.whiteboard.server.socket;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.MergeEngine;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;
import cn.edu.btbu.whiteboard.core.VersionStamp;
import cn.edu.btbu.whiteboard.server.room.RoomObjectsController.Operation;
import cn.edu.btbu.whiteboard.server.room.RoomObjectsController.Push;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.web.server.LocalServerPort;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class RoomObjectsIT extends BoardSocketFixture {
    @LocalServerPort private int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test void retryIsIdempotentAndIndependentPropertyEditsConverge() throws Exception {
        long room = createRoomOverHttp();
        String id = Long.toString(room), object = UUID.randomUUID().toString();
        ObjectDelta create = ObjectDelta.create(id, object, new VersionStamp(1, PEN), ObjectType.STICKY_NOTE,
                Map.of(POSITION, new Position(12, 34), SIZE, new Size(100, 85), TEXT, "想法"));
        try (Client peer = connect(room)) {
            join(peer, room, ERASER);
            assertThat(exchange(room, 0, create).statusCode()).isEqualTo(200);
            assertThat(peer.receive().path("type").asString()).isEqualTo("OBJECTS_CHANGED");
        }
        var initial = exchange(room, 0, create);
        assertThat(initial.statusCode()).isEqualTo(200);
        long cursor = json.readTree(initial.body()).get("cursor").asLong();
        assertThat(json.readTree(exchange(room, cursor, create).body()).get("operations").size()).isZero();

        ObjectDelta move = ObjectDelta.update(id, object, new VersionStamp(2, PEN),
                Map.of(POSITION, new Position(43, 61)));
        ObjectDelta recolor = ObjectDelta.update(id, object, new VersionStamp(2, ERASER), Map.of(COLOR, 0xffddddff));
        assertThat(exchange(room, cursor, recolor).statusCode()).isEqualTo(200);
        assertThat(exchange(room, cursor, move).statusCode()).isEqualTo(200);
        var replica = ObjectBoardState.empty(id);
        for (var operation : json.readTree(exchange(room, 0).body()).get("operations")) {
            replica = MergeEngine.apply(replica, ObjectWireCodec.decode(id, operation.get("counter").asLong(),
                    operation.get("deviceId").asString(), operation.get("payload").asString()));
        }
        var note = replica.getVisibleObjects().get(0);
        assertThat(note.get(POSITION)).isEqualTo(new Position(43, 61));
        assertThat(note.get(COLOR)).isEqualTo(0xffddddff);

        ObjectDelta conflicting = ObjectDelta.update(id, object, new VersionStamp(2, PEN),
                Map.of(POSITION, new Position(75, 75)));
        ObjectDelta third = ObjectDelta.update(id, object, new VersionStamp(3, PEN), Map.of(TEXT, "修改"));
        assertThat(exchange(room, cursor, third, conflicting).statusCode()).isEqualTo(409);
        assertThat(json.readTree(exchange(room, 0).body()).get("operations").size()).isEqualTo(3);
    }

    private HttpResponse<String> exchange(long room, long cursor, ObjectDelta... deltas) throws Exception {
        var ops = java.util.Arrays.stream(deltas).map(delta -> new Operation(delta.getVersion().getDeviceId(),
                delta.getVersion().getCounter(), ObjectWireCodec.encode(delta))).toList();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/rooms/" + room + "/objects/exchange"))
                .timeout(java.time.Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .header("X-Whiteboard-Token", roomStore.accessToken(room))
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(new Push(cursor, ops)))).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
