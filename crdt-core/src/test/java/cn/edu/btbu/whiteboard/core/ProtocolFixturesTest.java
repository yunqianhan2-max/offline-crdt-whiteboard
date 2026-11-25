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
