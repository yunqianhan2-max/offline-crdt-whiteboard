package cn.edu.btbu.whiteboard.ui;

import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;
import cn.edu.btbu.whiteboard.core.RoomPresence;
import okhttp3.MediaType;
import okhttp3.Request;
import cn.edu.btbu.whiteboard.sync.RoomAccess;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

public final class OnlineRoomScreenTest {
    @Test public void realMemberFeedAndObjectEditsReachTheSharedPage() throws Exception {
        String base = InstrumentationRegistry.getArguments().getString("collabBaseUrl");
        assumeNotNull(base);
        WhiteboardApp app = WhiteboardApp.from(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String previous = app.serverBaseUrl();
        app.setServerBaseUrl(base);
        WebSocket peer = null;
        try {
            JSONObject created = post(app, base + "/api/rooms", null, null);
            String room = created.getString("roomId");
            Intent intent = new Intent(app, LocalBoardActivity.class)
                    .putExtra(RoomActivity.EXTRA_ROOM_ID, room)
                    .putExtra(RoomActivity.EXTRA_ROOM_CODE, created.getString("roomCode"))
                    .putExtra(RoomActivity.EXTRA_ONLINE_ROOM, true);
            try (ActivityScenario<LocalBoardActivity> scenario = ActivityScenario.launch(intent)) {
                awaitView(scenario, view -> view instanceof TextView && "已同步".contentEquals(((TextView) view).getText()));
                String peerId = UUID.randomUUID().toString();
                CountDownLatch usersExchanged = new CountDownLatch(1);
                AtomicReference<Throwable> error = new AtomicReference<>();
                peer = app.httpClient().newWebSocket(RoomAccess.scope(new Request.Builder(), room)
                        .url(base + "/ws/presence?room=" + room).build(), new WebSocketListener() {
                    @Override public void onOpen(WebSocket socket, Response response) {
                        socket.send(new RoomPresence(peerId, "测试协作者", 2, room, 460, 420,
                                null, 0xff443377, 6, Collections.emptyList()).encode());
                    }
                    @Override public void onMessage(WebSocket socket, String text) {
                        RoomPresence.decode(text);
                        usersExchanged.countDown();
                    }
                    @Override public void onFailure(WebSocket socket, Throwable failure, Response response) {
                        error.set(failure);
                        usersExchanged.countDown();
                    }
                });
                assertTrue("Members should exchange presence state", usersExchanged.await(8, TimeUnit.SECONDS));
                assertNull(error.get());
                awaitView(scenario, view -> "协作成员，在线 2 人".equals(String.valueOf(view.getContentDescription())));
                scenario.onActivity(activity -> {
                    View roster = find(activity.getWindow().getDecorView(),
                            view -> "协作成员，在线 2 人".equals(String.valueOf(view.getContentDescription())));
                    assertTrue(roster.performClick());
                });
                awaitMemberSheet();
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                scenario.onActivity(activity -> {
                    View root = activity.getWindow().getDecorView();
                    assertTrue(find(root, view -> "图形".equals(String.valueOf(view.getContentDescription()))).performClick());
                    LocalInkView surface = activity.findViewById(R.id.ink_view);
                    float x = surface.getWidth() / 2f, y = surface.getHeight() / 2f;
                    long at = SystemClock.uptimeMillis();
                    touch(surface, at, MotionEvent.ACTION_DOWN, x - 90, y - 110);
                    touch(surface, at, MotionEvent.ACTION_MOVE, x + 80, y + 20);
                    touch(surface, at, MotionEvent.ACTION_UP, x + 80, y + 20);
                });
                String endpoint = base + "/api/rooms/" + room + "/objects/exchange";
                JSONArray changes = awaitOperations(app, endpoint, room, 1);
                ObjectDelta added = operation(room, changes.getJSONObject(0));
                assertEquals(ObjectDelta.Kind.CREATE_OBJECT, added.getKind());
                assertEquals(ObjectType.RECTANGLE, added.getType());
                scenario.onActivity(activity -> {
                    View button = find(activity.getWindow().getDecorView(),
                            view -> "撤销".equals(String.valueOf(view.getContentDescription())) && view.isEnabled());
                    assertNotNull(button);
                    button.performClick();
                });
                changes = awaitOperations(app, endpoint, room, 2);
                assertEquals(Boolean.FALSE, operation(room, changes.getJSONObject(1)).getProperties()
                        .get(cn.edu.btbu.whiteboard.core.ObjectProperty.VISIBLE).getValue());
                peer.close(1000, null);
                awaitView(scenario, view -> "协作成员，在线 1 人".equals(String.valueOf(view.getContentDescription())));
            }
        } finally {
            if (peer != null) peer.cancel();
            if (WhiteboardApp.DEFAULT_SERVER_BASE_URL.equals(previous)) app.resetServerBaseUrl();
            else app.setServerBaseUrl(previous);
        }
    }

    private static ObjectDelta operation(String room, JSONObject row) throws Exception {
        return ObjectWireCodec.decode(room, row.getLong("counter"), row.getString("deviceId"), row.getString("payload"));
    }

    private static JSONArray awaitOperations(WhiteboardApp app, String endpoint, String room, int count) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 9000;
        do {
            JSONArray operations = post(app, endpoint, room, new JSONObject().put("cursor", 0)
                    .put("operations", new JSONArray())).getJSONArray("operations");
            if (operations.length() >= count) return operations;
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Object edits did not reach the server");
    }

    private static JSONObject post(WhiteboardApp app, String endpoint, String room, JSONObject json) throws Exception {
        RequestBody body = json == null ? RequestBody.create(null, new byte[0])
                : RequestBody.create(MediaType.get("application/json"), json.toString());
        Request.Builder request = new Request.Builder().url(endpoint).post(body);
        if (room != null) RoomAccess.scope(request, room);
        try (Response response = app.httpClient().newCall(request.build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("HTTP " + response.code());
            return new JSONObject(response.body().string());
        }
    }

    private static void touch(View view, long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        try { assertTrue(view.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }

    private static void awaitView(ActivityScenario<LocalBoardActivity> scenario, Predicate<View> condition) {
        long deadline = SystemClock.uptimeMillis() + 12_000;
        boolean[] found = {false};
        do {
            scenario.onActivity(activity -> found[0] = find(activity.getWindow().getDecorView(), condition) != null);
            if (found[0]) return;
            SystemClock.sleep(70);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Expected collaboration UI did not appear");
    }

    private static void awaitMemberSheet() {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            var root = automation.getRootInActiveWindow();
            if (root != null && !root.findAccessibilityNodeInfosByText("测试协作者").isEmpty()
                    && !root.findAccessibilityNodeInfosByText("复制邀请码").isEmpty()) return;
            SystemClock.sleep(80);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Member sheet did not show the live peer and invite actions");
    }

    private static View find(View view, Predicate<View> condition) {
        if (condition.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), condition);
                if (child != null) return child;
            }
        }
        return null;
    }
}
