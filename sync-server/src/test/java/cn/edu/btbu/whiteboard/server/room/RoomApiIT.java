package cn.edu.btbu.whiteboard.server.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.server.store.BoardStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "WHITEBOARD_TEST_DB_URL", matches = "jdbc:mysql:.+")
class RoomApiIT {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private RoomStore store;

    @Autowired
    private RoomService rooms;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BoardStore boards;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("WHITEBOARD_TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("WHITEBOARD_TEST_DB_USER"));
        properties.add("spring.datasource.password", () -> System.getenv("WHITEBOARD_TEST_DB_PASSWORD"));
    }

    @Test
    void migratesTheFourTablesAndUsesRoomScopedKeys() {
        assertThat(jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
                String.class))
                .contains("room", "stroke", "stroke_tombstone", "accepted_update");
        RoomStore.Room first = rooms.createRoom();
        RoomStore.Room second = rooms.createRoom();
        String strokeId = UUID.randomUUID().toString();
        String opId = UUID.randomUUID() + ":9223372036854775807";

        for (long roomId : new long[]{first.roomId(), second.roomId()}) {
            jdbc.update("INSERT INTO stroke_tombstone (room_id, stroke_id) VALUES (?, ?)", roomId, strokeId);
            jdbc.update("INSERT INTO accepted_update (room_id, op_id, payload_hash) VALUES (?, ?, ?)",
                    roomId, opId, new byte[32]);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stroke_tombstone WHERE stroke_id = ?",
                Integer.class, strokeId)).isEqualTo(2);
        jdbc.update("""
                INSERT INTO stroke (room_id, stroke_id, device_id, order_counter, color_argb, width, points)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, first.roomId(), strokeId, UUID.randomUUID().toString(), 7L, -2937041, 6.5f, "[[136,192]]");
        assertThat(jdbc.queryForObject("""
                SELECT JSON_LENGTH(points) FROM stroke WHERE room_id = ? AND stroke_id = ?
                """, Integer.class, first.roomId(), strokeId)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO accepted_update (room_id, op_id, payload_hash) VALUES (?, ?, ?)",
                first.roomId(), opId, new byte[32])).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void sharesBackgroundAndNameUnderTheOriginalRoomCode() throws Exception {
        RoomStore.Room room = rooms.createRoom();
        String path = "/api/rooms/" + room.roomId() + "/canvas";
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(10, 8,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
        assertThat(http.send(request(path + "/background").header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        assertThat(http.send(request(path + "/name").header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"蓝图\"}")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
        JsonNode meta = json.readTree(get(path).body());
        assertThat(meta.path("name").asString()).isEqualTo("蓝图");
        assertThat(meta.path("revision").asLong()).isEqualTo(1);
        assertThat(http.send(request(path + "/background/1").GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()).body()).containsExactly(bytes.toByteArray());
        assertThat(store.findByCode(room.roomCode())).isPresent();
    }

    @Test
    void addsOrderedDocumentPagesAndAnIndependentBlankPage() throws Exception {
        RoomStore.Room room = rooms.createRoom();
        String path = "/api/rooms/" + room.roomId() + "/canvas/pages";
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 8,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
        String importPath = path + "/" + UUID.randomUUID() + "?reuseFirst=true";
        var incomplete = postPages(importPath, png.toByteArray(), false, false);
        assertThat(incomplete.statusCode()).isEqualTo(400);
        assertThat(json.readTree(get(path).body()).size()).isEqualTo(1);

        var imported = postPages(importPath, png.toByteArray(), true, false);
        assertThat(imported.statusCode()).isEqualTo(200);
        var result = json.readTree(imported.body());
        assertThat(result.path("firstPageId").asString()).isEqualTo(Long.toString(room.roomId()));
        assertThat(result.path("pages").size()).isEqualTo(2);
        assertThat(json.readTree(postPages(importPath, png.toByteArray(), true, false).body())).isEqualTo(result);
        String secondId = result.path("pages").get(1).path("id").asString();
        assertThat(boards.loadSnapshot(Long.parseLong(secondId))).contains(BoardState.empty(secondId));
        assertThat(http.send(request("/api/rooms/" + secondId + "/canvas/background/1").GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()).body()).containsExactly(png.toByteArray());

        var blank = postPages(path + "/" + UUID.randomUUID() + "?reuseFirst=false", null, true, true);
        assertThat(blank.statusCode()).isEqualTo(200);
        var pages = json.readTree(get(path).body());
        assertThat(pages.size()).isEqualTo(3);
        var last = pages.get(2);
        assertThat(last.path("id").asString()).isEqualTo(json.readTree(blank.body()).path("firstPageId").asString());
        assertThat(last.path("revision").asLong()).isZero();
        assertThat(store.findByCode(room.roomCode())).contains(room);
    }

    private HttpResponse<String> postPages(String path, byte[] png, boolean complete, boolean blank) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(bytes)) {
            if (blank) {
                zip.putNextEntry(new java.util.zip.ZipEntry("blank"));
                zip.closeEntry();
            } else {
                for (int i = 1; i <= 2; i++) {
                    zip.putNextEntry(new java.util.zip.ZipEntry(i + ".png"));
                    zip.write(png);
                    zip.closeEntry();
                }
            }
            if (complete) {
                zip.putNextEntry(new java.util.zip.ZipEntry("complete"));
                zip.closeEntry();
            }
        }
        return http.send(request(path).header("Content-Type", "application/zip")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void issuesAStableCredentialForARoomCreatedBeforeTheAccessMigration() throws Exception {
        String code = unusedCode();
        long id = RoomStore.nextRoomId();
        jdbc.update("INSERT INTO room (room_id, room_code) VALUES (?, ?)", id, code);
        String lookup = "/api/rooms/by-code/" + code;
        var first = get(lookup);
        assertThat(first.statusCode()).isEqualTo(200);
        JsonNode response = json.readTree(first.body());
        assertThat(response.path("roomId").asString()).isEqualTo(Long.toString(id));
        assertThat(response.path("roomToken").asString()).matches("[A-Za-z0-9_-]{43}");
        assertThat(json.readTree(get(lookup).body())).isEqualTo(response);
    }

    @Test
    void createsAndFindsARoomUsingTheSameStringId() throws Exception {
        HttpResponse<String> created = http.send(request("/api/rooms")
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode body = json.readTree(created.body());
        assertThat(body.path("roomId").asString()).matches("[1-9][0-9]*");
        assertThat(Long.parseLong(body.path("roomId").asString())).isBetween(1L << 52, (1L << 53) - 1);
        assertThat(body.path("roomId").isString()).isTrue();
        String code = body.path("roomCode").asString();
        assertThat(code).matches("[2-9A-HJ-NP-Z]{6}");
        assertThat(created.headers().firstValue("Location")).contains("/api/rooms/by-code/" + code);
        assertThat(store.findByCode(code)).get().extracting(RoomStore.Room::maxSeenCounter).isEqualTo(0L);
        jdbc.update("UPDATE room SET max_seen_counter = ? WHERE room_code = ?", 9L, code);
        assertThat(store.findByCode(code)).get().extracting(RoomStore.Room::maxSeenCounter).isEqualTo(9L);

        HttpResponse<String> found = get("/api/rooms/by-code/" + code.toLowerCase(Locale.ROOT));
        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(json.readTree(found.body())).isEqualTo(body);
    }

    @Test
    void distinguishesInvalidAndUnknownRoomCodes() throws Exception {
        HttpResponse<String> invalid = get("/api/rooms/by-code/I0O123");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(json.readTree(invalid.body()).path("code").asString()).isEqualTo("INVALID_ROOM_CODE");
        assertThat(get("/api/rooms/by-code/%C5%BF23456").statusCode()).isEqualTo(400);

        HttpResponse<String> absent = get("/api/rooms/by-code/" + unusedCode());
        assertThat(absent.statusCode()).isEqualTo(404);
        assertThat(json.readTree(absent.body()).path("code").asString()).isEqualTo("ROOM_NOT_FOUND");
    }

    @Test
    void retriesAfterARealUniqueKeyCollision() {
        RoomStore.Room occupied = rooms.createRoom();
        String freeCode = unusedCode();
        AtomicInteger calls = new AtomicInteger();
        RoomService retrying = new RoomService(store, () -> calls.getAndIncrement() == 0
                ? occupied.roomCode() : freeCode);

        assertThat(retrying.createRoom().roomCode()).isEqualTo(freeCode);
        assertThat(calls).hasValue(2);
        assertThat(store.findByCode(occupied.roomCode())).contains(occupied);
    }

    @Test
    void loadsAnEmptyRoomAndDistinguishesAnUnknownOne() {
        RoomStore.Room room = rooms.createRoom();
        assertThat(boards.loadSnapshot(room.roomId())).contains(BoardState.empty(Long.toString(room.roomId())));
        assertThat(boards.loadSnapshot(0)).isEmpty();
    }

    @Test
    void restoresSavedPointsCountersAndErasuresForOnlyTheRequestedRoom() {
        RoomStore.Room room = rooms.createRoom();
        RoomStore.Room other = rooms.createRoom();
        String deviceId = UUID.randomUUID().toString();
        String erased = UUID.randomUUID().toString();
        String visible = UUID.randomUUID().toString();
        String unseen = UUID.randomUUID().toString();
        String foreign = UUID.randomUUID().toString();
        jdbc.update("UPDATE room SET max_seen_counter = ? WHERE room_id = ?", 9L, room.roomId());
        jdbc.update("UPDATE room SET max_seen_counter = ? WHERE room_id = ?", 90L, other.roomId());
        for (String id : List.of(erased, visible, foreign)) {
            long owner = id.equals(foreign) ? other.roomId() : room.roomId();
            jdbc.update("""
                    INSERT INTO stroke (room_id, stroke_id, device_id, order_counter, color_argb, width, points)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, owner, id, deviceId, 7L, -2937041, 6.5f, "[[136,192],[0,1000]]");
        }
        for (String id : List.of(erased, unseen)) {
            jdbc.update("INSERT INTO stroke_tombstone (room_id, stroke_id) VALUES (?, ?)", room.roomId(), id);
        }
        jdbc.update("INSERT INTO stroke_tombstone (room_id, stroke_id) VALUES (?, ?)", other.roomId(), visible);

        BoardState snapshot = boards.loadSnapshot(room.roomId()).orElseThrow();
        assertThat(snapshot.getRoomId()).isEqualTo(Long.toString(room.roomId()));
        assertThat(snapshot.getMaxSeenCounter()).isEqualTo(9L);
        assertThat(snapshot.getStrokes()).containsOnlyKeys(erased, visible);
        assertThat(snapshot.getTombstones()).containsExactlyInAnyOrder(erased, unseen);
        assertThat(snapshot.getVisibleStrokes()).containsExactly(new InkStroke(
                visible, deviceId, 7L, -2937041, 6.5f, List.of(new InkPoint(136, 192), new InkPoint(0, 1000))));
    }

    @Test
    void authorizesOnlyMatchingRoomCredentials() throws Exception {
        RoomStore.Room first = rooms.createRoom();
        RoomStore.Room other = rooms.createRoom();
        String path = "/api/rooms/" + first.roomId() + "/canvas/snapshot";
        var endpoint = URI.create("http://127.0.0.1:" + port + path);
        var noToken = HttpRequest.newBuilder(endpoint).GET().build();
        assertThat(http.send(noToken, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        var wrongToken = HttpRequest.newBuilder(endpoint)
                .header("X-Whiteboard-Token", other.accessToken()).GET().build();
        assertThat(http.send(wrongToken, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(get(path).statusCode()).isEqualTo(200);
    }

    private HttpRequest.Builder request(String route) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route))
                .timeout(java.time.Duration.ofSeconds(5));
        var room = java.util.regex.Pattern.compile("^/api/rooms/([0-9]+)/").matcher(route);
        if (room.find()) {
            Long root = store.rootOf(Long.parseLong(room.group(1)));
            if (root != null) builder.header("X-Whiteboard-Token", store.accessToken(root));
        }
        return builder;
    }

    private HttpResponse<String> get(String route) throws Exception {
        return http.send(request(route).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private String unusedCode() {
        String code;
        do {
            code = RoomService.newCode();
        } while (store.findByCode(code).isPresent());
        return code;
    }
}
