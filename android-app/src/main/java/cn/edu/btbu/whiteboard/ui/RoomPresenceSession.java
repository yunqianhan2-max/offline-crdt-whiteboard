package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.RoomPresence;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import cn.edu.btbu.whiteboard.sync.RoomAccess;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** Owns the room-wide member feed while the activity is visible. */
final class RoomPresenceSession {
    static final long CURSOR_TTL = 4_000;
    private static final long MEMBER_TTL = 14_000;
    private static final long HEARTBEAT = 3_000;
    private static final long FRAME_INTERVAL = 50;

    record Member(RoomPresence state, long receivedAt, long movedAt) {}

    final String self = UUID.randomUUID().toString();
    private final String nickname;
    private final int avatar;
    private final Request request;
    private final OkHttpClient client;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<List<Member>> onRoster;
    private final Map<String, Member> peers = new LinkedHashMap<>();
    private final Runnable reconnect = this::connect;
    private final Runnable heartbeat = this::onHeartbeat;
    private final Runnable transmit = this::send;
    private WebSocket socket;
    private boolean started, supported, frameScheduled;
    private volatile boolean opened;
    private String page, selected;
    private long lastSend, lastPointer;
    private int attempts, color;
    private float x = -1, y = -1, width = 4;
    private List<InkPoint> preview = Collections.emptyList();

    RoomPresenceSession(WhiteboardApp app, String room, String page, UserProfile profile,
                        Consumer<List<Member>> onRoster) {
        this.page = page;
        this.onRoster = onRoster;
        nickname = profile.nickname().isEmpty() ? "访客" : profile.nickname();
        avatar = Math.max(0, Math.min(7, profile.avatar()));
        client = app.httpClient().newBuilder().pingInterval(8, TimeUnit.SECONDS).build();
        request = RoomAccess.scope(new Request.Builder(), room).url(okhttp3.HttpUrl.get(app.serverBaseUrl()).newBuilder()
                .addPathSegments("ws/presence").addQueryParameter("room", room).build()).build();
    }

    boolean isAvailable() { return opened; }

    void start() {
        if (started) return;
        started = true;
        attempts = 0;
        connect();
        main.postDelayed(heartbeat, HEARTBEAT);
    }

    void stop() {
        started = opened = false;
        main.removeCallbacks(reconnect);
        main.removeCallbacks(heartbeat);
        main.removeCallbacks(transmit);
        frameScheduled = false;
        if (socket != null) socket.close(1000, "Room hidden");
        socket = null;
        peers.clear();
        clearPointer();
        publish();
    }

    void page(String id) {
        if (id.equals(page)) return;
        page = id;
        selected = null;
        clearPointer();
        scheduleFrame();
        publish();
    }

    void selection(String id) {
        selected = id;
        scheduleFrame();
    }

    void pointer(float x, float y, List<StrokePoint> draft, int color, float width) {
        this.x = Math.max(0, Math.min(1000, x));
        this.y = Math.max(0, Math.min(1000, y));
        this.color = color;
        this.width = Math.max(1, Math.min(200, width));
        lastPointer = SystemClock.elapsedRealtime();
        int size = draft.size();
        List<InkPoint> points = new ArrayList<>(Math.min(size, RoomPresence.POINT_LIMIT));
        int step = Math.max(1, (size + RoomPresence.POINT_LIMIT - 2) / (RoomPresence.POINT_LIMIT - 1));
        for (int i = 0; i < size - 1; i += step) points.add(point(draft.get(i)));
        if (size > 0) points.add(point(draft.get(size - 1)));
        preview = points;
        scheduleFrame();
    }

    void finishPreview() {
        preview = Collections.emptyList();
        scheduleFrame();
    }

    private static InkPoint point(StrokePoint value) {
        return new InkPoint(Math.max(0, Math.min(1000, Math.round(value.x()))),
                Math.max(0, Math.min(1000, Math.round(value.y()))));
    }

    private void connect() {
        if (!started || socket != null) return;
        socket = client.newWebSocket(request, new WebSocketListener() {
            @Override public void onOpen(WebSocket ws, Response response) {
                main.post(() -> {
                    if (ws != socket) return;
                    opened = supported = true;
                    attempts = 0;
                    send();
                    publish();
                });
            }

            @Override public void onMessage(WebSocket ws, String text) {
                main.post(() -> {
                    if (ws != socket || !opened) return;
                    if (text.startsWith("leave:")) {
                        peers.remove(text.substring(6));
                    } else {
                        try {
                            RoomPresence peer = RoomPresence.decode(text);
                            if (!self.equals(peer.id)) {
                                long now = SystemClock.elapsedRealtime();
                                Member old = peers.get(peer.id);
                                boolean stationary = old != null && old.state().pageId.equals(peer.pageId)
                                        && old.state().x == peer.x && old.state().y == peer.y;
                                peers.put(peer.id, new Member(peer, now, stationary ? old.movedAt() : now));
                            }
                        } catch (IllegalArgumentException ignored) { return; }
                    }
                    publish();
                });
            }

            @Override public void onClosing(WebSocket ws, int code, String reason) { ws.close(1000, null); }
            @Override public void onClosed(WebSocket ws, int code, String reason) {
                main.post(() -> disconnected(ws, false));
            }
            @Override public void onFailure(WebSocket ws, Throwable failure, Response response) {
                boolean unsupported = response != null && (response.code() == 404 || response.code() == 405);
                if (response != null && response.body() != null) response.close();
                main.post(() -> disconnected(ws, unsupported));
            }
        });
    }

    private void disconnected(WebSocket failed, boolean missingEndpoint) {
        if (socket != failed) return;
        socket = null;
        opened = false;
        peers.clear();
        publish();
        if (started) {
            long delay = missingEndpoint && !supported ? 30_000 : (1000L << Math.min(5, attempts++));
            main.postDelayed(reconnect, delay);
        }
    }

    private void scheduleFrame() {
        if (!opened || frameScheduled) return;
        frameScheduled = true;
        main.postDelayed(transmit, Math.max(0, FRAME_INTERVAL - (SystemClock.elapsedRealtime() - lastSend)));
    }

    private void send() {
        frameScheduled = false;
        if (!opened || socket == null) return;
        main.removeCallbacks(transmit);
        lastSend = SystemClock.elapsedRealtime();
        if (lastSend - lastPointer >= CURSOR_TTL) clearPointer();
        socket.send(new RoomPresence(self, nickname, avatar, page, x, y, selected, color, width, preview).encode());
    }

    private void clearPointer() {
        x = y = -1;
        preview = Collections.emptyList();
    }

    private void onHeartbeat() {
        long now = SystemClock.elapsedRealtime();
        Iterator<Member> it = peers.values().iterator();
        while (it.hasNext()) if (now - it.next().receivedAt >= MEMBER_TTL) it.remove();
        scheduleFrame();
        publish();
        if (started) main.postDelayed(heartbeat, HEARTBEAT);
    }

    private void publish() { onRoster.accept(new ArrayList<>(peers.values())); }
}
