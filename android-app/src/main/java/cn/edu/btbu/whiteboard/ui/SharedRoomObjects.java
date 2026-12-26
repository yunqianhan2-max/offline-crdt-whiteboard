package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.sync.RoomAccess;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.ObjectOperationEntity;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class SharedRoomObjects {
    enum Link { CONNECTING, READY, OFFLINE, UNSUPPORTED, ERROR }

    interface Listener {
        void objects(ObjectBoardState board);
        void sync(Link link, int pending);
        void editFailed();
    }

    private static final MediaType JSON = MediaType.get("application/json");
    private final WhiteboardApp app;
    private final String room;
    private final FreeBoardRepository repo;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Runnable wake = this::exchange;
    private final String namespace;
    private final HttpUrl baseUrl;
    private String page, key;
    private boolean visible, loaded, inFlight, closed, eager;
    private int epoch, pending, retry;
    private Link link = Link.CONNECTING;
    private Call call;

    SharedRoomObjects(WhiteboardApp app, String room, Listener listener) {
        this.app = app;
        this.room = room;
        this.listener = listener;
        repo = new FreeBoardRepository(app.database());
        baseUrl = HttpUrl.get(app.serverBaseUrl());
        namespace = UUID.nameUUIDFromBytes(baseUrl.toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    void selectPage(String next) {
        if (next.equals(page)) return;
        stopRequest();
        page = next;
        key = "shared:" + namespace + ":" + next;
        String active = key;
        int requestEpoch = epoch;
        loaded = false;
        pending = retry = 0;
        setLink(Link.CONNECTING);
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            try {
                repo.openShared(active);
                ObjectBoardState state = repo.loadShared(active);
                int count = repo.sharedPending(active);
                main.post(() -> {
                    if (!current(requestEpoch)) return;
                    loaded = true;
                    pending = count;
                    listener.objects(state);
                    setLink(link);
                    exchange();
                });
            } catch (RuntimeException failure) {
                Log.w("SharedRoomObjects", "Cannot open cached objects", failure);
                main.post(() -> { if (current(requestEpoch)) setLink(Link.ERROR); });
            }
        });
    }

    void start() {
        visible = true;
        exchange();
    }

    void stop() {
        visible = false;
        main.removeCallbacks(wake);
        if (call != null) call.cancel();
    }

    void close() {
        visible = false;
        closed = true;
        stopRequest();
    }

    void retry() {
        retry = 0;
        eager = true;
        exchange();
    }

    private void stopRequest() {
        epoch++;
        main.removeCallbacks(wake);
        if (call != null) call.cancel();
        call = null;
        inFlight = false;
        eager = false;
    }

    void edit(Edit edit, java.util.function.Consumer<ObjectBoardState> committed, Runnable failed) {
        if (!loaded || closed) { failed.run(); return; }
        String active = key;
        int requestEpoch = epoch;
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            try {
                ObjectBoardState state = repo.saveShared(active, edit);
                int count = repo.sharedPending(active);
                main.post(() -> {
                    if (!current(requestEpoch)) return;
                    pending = count;
                    committed.accept(state);
                    listener.objects(state);
                    setLink(link);
                    eager = true;
                    if (link != Link.UNSUPPORTED && link != Link.ERROR) exchange();
                });
            } catch (RuntimeException failure) {
                Log.w("SharedRoomObjects", "Cannot save shared objects", failure);
                main.post(() -> {
                    if (!current(requestEpoch)) return;
                    failed.run();
                    listener.editFailed();
                });
            }
        });
    }

    private void exchange() {
        if (!visible || !loaded || closed || inFlight) return;
        main.removeCallbacks(wake);
        inFlight = true;
        eager = false;
        String active = key;
        String target = page;
        int requestEpoch = epoch;
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            try {
                FreeBoardRepository.Transmission tx = repo.transmission(active);
                JSONObject body = new JSONObject().put("cursor", tx.cursor());
                JSONArray outgoing = new JSONArray();
                long uploaded = 0;
                for (ObjectOperationEntity row : tx.pending()) {
                    outgoing.put(new JSONObject().put("deviceId", row.deviceId)
                            .put("counter", row.counter).put("payload", row.payload));
                    uploaded = row.counter;
                }
                body.put("operations", outgoing);
                HttpUrl url = baseUrl.newBuilder().addPathSegments("api/rooms")
                        .addPathSegment(target).addPathSegments("objects/exchange").build();
                Request request = RoomAccess.scope(new Request.Builder(), room).url(url)
                        .post(RequestBody.create(JSON, body.toString())).build();
                long lastUploaded = uploaded;
                main.post(() -> dispatch(requestEpoch, request, active, tx.cursor(), lastUploaded));
            } catch (Exception error) {
                main.post(() -> finish(requestEpoch, null, Link.ERROR, 0, false));
            }
        });
    }

    private void dispatch(int requestEpoch, Request request, String active, long previous, long uploaded) {
        if (!current(requestEpoch)) return;
        if (!visible) { inFlight = false; return; }
        call = app.httpClient().newCall(request);
        call.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> finish(requestEpoch, null, Link.OFFLINE, 0, false));
            }

            @Override public void onResponse(Call call, Response response) {
                try (Response result = response) {
                    if (!result.isSuccessful()) {
                        Link status = result.code() == 404 || result.code() == 405 ? Link.UNSUPPORTED : Link.ERROR;
                        main.post(() -> finish(requestEpoch, null, status, 0, false));
                        return;
                    }
                    JSONObject payload = new JSONObject(result.body().string());
                    long cursor = payload.getLong("cursor");
                    boolean more = payload.getBoolean("more");
                    JSONArray operations = payload.getJSONArray("operations");
                    if (cursor < previous || operations.length() > 32 || more && cursor == previous) {
                        throw new IOException("Invalid shared object cursor");
                    }
                    List<ObjectOperationEntity> incoming = new ArrayList<>();
                    for (int i = 0; i < operations.length(); i++) {
                        JSONObject item = operations.getJSONObject(i);
                        incoming.add(new ObjectOperationEntity(active, item.getLong("counter"),
                                item.getString("deviceId"), item.getString("payload")));
                    }
                    BoardDatabase.WRITE_EXECUTOR.execute(() -> {
                        try {
                            ObjectBoardState state = uploaded == 0 && incoming.isEmpty() && cursor == previous
                                    ? null : repo.receiveShared(active, cursor, uploaded, incoming);
                            int count = repo.sharedPending(active);
                            main.post(() -> finish(requestEpoch, state, Link.READY, count, more));
                        } catch (RuntimeException failure) {
                            main.post(() -> finish(requestEpoch, null, Link.ERROR, 0, false));
                        }
                    });
                } catch (Exception error) {
                    main.post(() -> finish(requestEpoch, null, Link.ERROR, 0, false));
                }
            }
        });
    }

    private void finish(int requestEpoch, ObjectBoardState state, Link next, int count, boolean more) {
        if (!current(requestEpoch)) return;
        inFlight = false;
        call = null;
        long delay;
        if (next == Link.READY) {
            retry = 0;
            pending = count;
            delay = more || pending > 0 || eager ? 0 : -1;
            if (state != null) listener.objects(state);
        } else {
            delay = next == Link.UNSUPPORTED ? 30_000 : (1000L << Math.min(5, retry++));
        }
        setLink(next);
        if (visible && delay >= 0) main.postDelayed(wake, delay);
    }

    private boolean current(int token) { return !closed && token == epoch; }
    private void setLink(Link status) { link = status; listener.sync(status, pending); }
}
