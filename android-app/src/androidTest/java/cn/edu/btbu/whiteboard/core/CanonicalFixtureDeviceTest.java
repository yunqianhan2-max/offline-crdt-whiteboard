package cn.edu.btbu.whiteboard.core;

import android.content.res.AssetManager;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;

@RunWith(AndroidJUnit4.class)
public class CanonicalFixtureDeviceTest {
    private String readFixture(String name) throws IOException {
        AssetManager assets = InstrumentationRegistry.getInstrumentation().getContext().getAssets();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(assets.open(name), StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
            }
            return text.toString();
        }
    }

    @Test
    public void androidMatchesSharedRoomDigestsAndDrawingOrder() throws Exception {
        JSONObject expected = new JSONObject(readFixture("expected-board.json"));
        JSONArray cases = expected.getJSONArray("cases");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject example = cases.getJSONObject(i);
            BoardState state = BoardState.empty(expected.getString("roomId"));
            JSONArray frames = example.getJSONArray("frames");
            for (int j = 0; j < frames.length(); j++) {
                SyncMessageCodec.Message frame = SyncMessageCodec.decode(readFixture(frames.getString(j)));
                switch (frame.type) {
                    case UPDATE: state = MergeEngine.apply(state, frame.update); break;
                    case SNAPSHOT: state = MergeEngine.merge(state, frame.snapshot); break;
                    default: throw new AssertionError(frame.type);
                }
            }
            assertEquals(frames.toString(), example.getString("sha256"), CanonicalCodec.sha256(state));
            JSONArray expectedIds = example.getJSONArray("visibleIdsBottomToTop");
            List<InkStroke> visible = state.getVisibleStrokes();
            assertEquals(expectedIds.length(), visible.size());
            for (int j = 0; j < visible.size(); j++) {
                assertEquals(expectedIds.getString(j), visible.get(j).getStrokeId());
            }
        }
    }
}
