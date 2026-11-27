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

public class CanonicalCodecTest {
    private static JsonObject fixture(String name) throws IOException {
        InputStream input = CanonicalCodecTest.class.getResourceAsStream("/" + name);
        assertNotNull(name, input);
        try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static BoardState replay(String room, List<SyncMessageCodec.Message> frames) {
        BoardState state = BoardState.empty(room);
        for (SyncMessageCodec.Message frame : frames) {
            switch (frame.type) {
                case UPDATE: state = MergeEngine.apply(state, frame.update); break;
                case SNAPSHOT: state = MergeEngine.merge(state, frame.snapshot); break;
                default: throw new AssertionError(frame.type);
            }
        }
        return state;
    }

    @Test
    public void fixtureDigestsAndDrawingOrderSurviveReversedDelivery() throws IOException {
        JsonObject expected = fixture("expected-board.json");
        for (JsonElement item : expected.getAsJsonArray("cases")) {
            JsonObject example = item.getAsJsonObject();
            List<SyncMessageCodec.Message> frames = new ArrayList<>();
            for (JsonElement name : example.getAsJsonArray("frames")) {
                frames.add(SyncMessageCodec.decode(fixture(name.getAsString()).toString()));
            }
            String room = expected.get("roomId").getAsString();
            BoardState forward = replay(room, frames);
            Collections.reverse(frames);
            BoardState reversed = replay(room, frames);
            assertArrayEquals(CanonicalCodec.encode(forward), CanonicalCodec.encode(reversed));
            assertEquals(example.get("sha256").getAsString(), CanonicalCodec.sha256(forward));
            JsonArray visible = new JsonArray();
            for (InkStroke stroke : forward.getVisibleStrokes()) {
                visible.add(stroke.getStrokeId());
            }
            assertEquals(example.get("visibleIdsBottomToTop"), visible);
        }
    }

    @Test
    public void canonicalBytesKeepExactWidthOrderedPointsHiddenInkAndFullCounter() {
        String id = "00000000-0000-4000-8000-000000000002";
        String author = "00000000-0000-4000-8000-000000000001";
        InkStroke hidden = new InkStroke(id, author, 1, -1, 0.1f,
                Arrays.asList(new InkPoint(1000, 10), new InkPoint(0, 9)));
        BoardState state = MergeEngine.fromSnapshot("房间", Collections.singletonList(hidden),
                Arrays.asList(id, author), Long.MAX_VALUE);
        String json = "{\"version\":1,\"roomId\":\"房间\",\"strokes\":[{\"strokeId\":\"" + id
                + "\",\"deviceId\":\"" + author + "\",\"orderCounter\":1,\"colorArgb\":-1,"
                + "\"width\":0.100000001490116119384765625,\"points\":[[1000,10],[0,9]]}],"
                + "\"tombstones\":[\"" + author + "\",\"" + id + "\"],\"maxSeenCounter\":9223372036854775807}";
        assertArrayEquals(json.getBytes(StandardCharsets.UTF_8), CanonicalCodec.encode(state));
    }
}
