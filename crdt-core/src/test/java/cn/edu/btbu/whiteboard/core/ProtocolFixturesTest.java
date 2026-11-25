package cn.edu.btbu.whiteboard.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/** 直接读取 docs/fixtures，校验队友拿到的文件和核心模型算出的结果。 */
public class ProtocolFixturesTest {
    private static final String ROOM = "42";
    private static final String RED_ID = "00000000-0000-4000-8000-000000000101";
    private static final String BLUE_ID = "00000000-0000-4000-8000-000000000102";

    private JsonObject load(String filename, String type) throws IOException {
        InputStream stream = getClass().getResourceAsStream("/" + filename);
        assertNotNull("Missing protocol fixture " + filename, stream);
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            JsonObject frame = JsonParser.parseReader(reader).getAsJsonObject();
            assertEquals(1, frame.get("version").getAsInt());
            assertEquals(type, frame.get("type").getAsString());
            assertEquals(ROOM, frame.get("roomId").getAsString());
            return frame;
        }
    }

    private InkStroke stroke(JsonObject value) {
        List<InkPoint> points = new ArrayList<>();
        for (JsonElement element : value.getAsJsonArray("points")) {
            JsonArray pair = element.getAsJsonArray();
            assertEquals(2, pair.size());
            points.add(new InkPoint(pair.get(0).getAsInt(), pair.get(1).getAsInt()));
        }
        return new InkStroke(value.get("strokeId").getAsString(), value.get("deviceId").getAsString(),
                value.get("orderCounter").getAsLong(), value.get("colorArgb").getAsInt(),
                value.get("width").getAsFloat(), points);
    }

    private List<String> ids(JsonArray values) {
        List<String> ids = new ArrayList<>();
        for (JsonElement value : values) {
            ids.add(value.getAsString());
        }
        return ids;
    }

    private InkDelta addFixture() throws IOException {
        JsonObject frame = load("add-stroke.json", "UPDATE");
        JsonObject delta = frame.getAsJsonObject("delta");
        assertEquals("ADD", delta.get("kind").getAsString());
        InkDelta add = InkDelta.add(ROOM, stroke(delta.getAsJsonObject("stroke")));
        assertEquals(add.getDeviceId(), frame.get("deviceId").getAsString());
        assertEquals(add.getCounter(), frame.get("counter").getAsLong());
        assertEquals(add.getOpId(), frame.get("opId").getAsString());
        return add;
    }

    private InkDelta eraseFixture() throws IOException {
        JsonObject frame = load("erase-strokes.json", "UPDATE");
        JsonObject delta = frame.getAsJsonObject("delta");
        assertEquals("ERASE", delta.get("kind").getAsString());
        InkDelta erase = InkDelta.erase(ROOM, frame.get("deviceId").getAsString(),
                frame.get("counter").getAsLong(), ids(delta.getAsJsonArray("strokeIds")));
        assertEquals(erase.getOpId(), frame.get("opId").getAsString());
        return erase;
    }

    private BoardState snapshotFixture() throws IOException {
        JsonObject state = load("room-snapshot.json", "SNAPSHOT").getAsJsonObject("state");
        List<InkStroke> strokes = new ArrayList<>();
        for (JsonElement value : state.getAsJsonArray("strokes")) {
            strokes.add(stroke(value.getAsJsonObject()));
        }
        return MergeEngine.fromSnapshot(ROOM, strokes, ids(state.getAsJsonArray("tombstones")),
                state.get("maxSeenCounter").getAsLong());
    }

    @Test
    public void canvasFixtureHasTheDocumentedColorWidthAndPoints() throws IOException {
        InkStroke red = addFixture().getStroke();
        assertEquals(RED_ID, red.getStrokeId());
        assertEquals(0xffd32f2f, red.getColorArgb());
        assertEquals(6.5f, red.getWidth(), 0.0f);
        assertEquals(Arrays.asList(new InkPoint(120, 180), new InkPoint(136, 192),
                new InkPoint(145, 210)), red.getPoints());
    }

    @Test
    public void ackHasOnlyVersionTypeAndTheOriginalUpdateKey() throws IOException {
        JsonObject ack = load("ack.json", "ACK");
        InkDelta update = addFixture();
        assertEquals(4, ack.size());
        assertEquals("1", ack.get("version").toString());
        assertTrue(ack.getAsJsonPrimitive("roomId").isString());
        assertTrue(ack.getAsJsonPrimitive("opId").isString());
        assertEquals(update.getRoomId(), ack.get("roomId").getAsString());
        assertEquals(update.getOpId(), ack.get("opId").getAsString());
    }

    @Test
    public void sharedCodecReadsAndWritesTheTeamFixtures() throws IOException {
        for (String fixture : Arrays.asList("add-stroke.json", "erase-strokes.json")) {
            JsonObject frame = load(fixture, "UPDATE");
            SyncMessageCodec.Message msg = SyncMessageCodec.decode(frame.toString());
            assertEquals(SyncMessageCodec.Type.UPDATE, msg.type);
            assertEquals(frame, JsonParser.parseString(SyncMessageCodec.encodeUpdate(msg.update)));
        }
        JsonObject snapshot = load("room-snapshot.json", "SNAPSHOT");
        SyncMessageCodec.Message msg = SyncMessageCodec.decode(snapshot.toString());
        assertEquals(snapshotFixture(), msg.snapshot);
        assertEquals(snapshot, JsonParser.parseString(SyncMessageCodec.encodeSnapshot(msg.snapshot)));
        JsonObject ack = load("ack.json", "ACK");
        msg = SyncMessageCodec.decode(ack.toString());
        assertEquals(ack, JsonParser.parseString(SyncMessageCodec.encodeAck(msg.roomId, msg.opId)));
        String device = addFixture().getDeviceId();
        msg = SyncMessageCodec.decode(SyncMessageCodec.encodeJoin(ROOM, device));
        assertEquals(SyncMessageCodec.Type.JOIN, msg.type);
        assertEquals(ROOM, msg.roomId);
        assertEquals(device, msg.deviceId);
    }

    @Test
    public void sharedCodecRejectsInvalidIdentifiersNumbersAndCoordinates() throws IOException {
        String add = load("add-stroke.json", "UPDATE").toString();
        for (String invalid : Arrays.asList(
                add.replace("\"version\":1", "\"version\":2"),
                add.replace("\"counter\":7", "\"counter\":\"7\""),
                add.replace("\"orderCounter\":7", "\"orderCounter\":8"),
                add.replace(":7\"", ":07\""),
                add.replace("[120,180]", "[1001,180]"),
                add.replace("[120,180]", "[0.5,180]"),
                add.replace("[120,180]", "[4294967296,180]"),
                add.replace(RED_ID, "not-a-uuid"),
                add.replace("\"width\":6.5", "\"width\":1e999"),
                add + "{}")) {
            assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.decode(invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.encodeAck(ROOM, RED_ID + ":01"));
        assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.encodeAck(ROOM, RED_ID + ":9223372036854775808"));
    }

    @Test
    public void snapshotAndEraseLimitsAreCheckedBeforeMerging() throws IOException {
        JsonObject frame = load("room-snapshot.json", "SNAPSHOT");
        JsonObject state = frame.getAsJsonObject("state");
        state.addProperty("maxSeenCounter", Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, SyncMessageCodec.decode(frame.toString()).snapshot.getMaxSeenCounter());
        state.addProperty("maxSeenCounter", 0);
        assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.decode(frame.toString()));

        JsonObject erase = load("erase-strokes.json", "UPDATE");
        JsonArray targets = new JsonArray();
        erase.getAsJsonObject("delta").add("strokeIds", targets);
        for (int i = 0; i < SyncMessageCodec.MAX_ERASE_IDS; i++) {
            targets.add(RED_ID);
        }
        assertEquals(Collections.singleton(RED_ID), SyncMessageCodec.decode(erase.toString()).update.getErasedStrokeIds());
        targets.add(RED_ID);
        assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.decode(erase.toString()));
    }

    @Test
    public void frameLimitCountsUtf8BytesOnSendAndReceive() {
        String join = SyncMessageCodec.encodeJoin("a", RED_ID);
        int asciiRoomLength = SyncMessageCodec.MAX_UPDATE_BYTES - join.length() + 1;
        char[] chars = new char[asciiRoomLength];
        Arrays.fill(chars, 'a');
        String room = new String(chars);
        assertEquals(room, SyncMessageCodec.decode(SyncMessageCodec.encodeJoin(room, RED_ID)).roomId);
        chars[0] = '房';
        String oversized = new String(chars);
        assertThrows(IllegalArgumentException.class, () -> SyncMessageCodec.encodeJoin(oversized, RED_ID));
        assertThrows(IllegalArgumentException.class, () ->
                SyncMessageCodec.decode(join.replace("\"a\"", "\"" + oversized + "\"")));
    }

    @Test
    public void updatesAndSnapshotConvergeInEitherOrder() throws IOException {
        InkDelta red = addFixture();
        InkDelta erase = eraseFixture();
        BoardState local = MergeEngine.apply(BoardState.empty(ROOM), erase);
        local = MergeEngine.apply(local, red);
        local = MergeEngine.apply(local, red);
        assertEquals(1, local.getStrokes().size());
        assertEquals(2, local.getTombstones().size());
        assertTrue(local.getVisibleStrokes().isEmpty());
        assertEquals(9, local.getMaxSeenCounter());

        BoardState snapshot = snapshotFixture();
        BoardState joined = MergeEngine.merge(local, snapshot);
        assertEquals(snapshot, joined);
        assertEquals(joined, MergeEngine.apply(MergeEngine.apply(snapshot, red), erase));
        assertEquals(2, joined.getStrokes().size());
        InkStroke blue = joined.getStrokes().get(BLUE_ID);
        assertNotNull(blue);
        assertEquals(Collections.singletonList(blue), joined.getVisibleStrokes());
        assertEquals(0xff1565c0, blue.getColorArgb());
        assertEquals(9, joined.getMaxSeenCounter());
    }
}
