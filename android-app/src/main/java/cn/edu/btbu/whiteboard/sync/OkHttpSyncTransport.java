package cn.edu.btbu.whiteboard.sync;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** WebSocket transport for the room synchronization client. */
public final class OkHttpSyncTransport implements SyncTransport {

    private final OkHttpClient client;
    private final String room;
    private volatile WebSocket webSocket;

    public OkHttpSyncTransport(OkHttpClient client, String room) {
        this.client = client;
        this.room = room;
    }

    @Override
    public void connect(String url, Listener listener) {
        Request request = RoomAccess.scope(new Request.Builder().url(url), room).build();
        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                listener.onOpen();
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                listener.onMessage(text);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                String detail = response == null ? null : "HTTP " + response.code();
                listener.onFailure(t, detail);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                listener.onClosed(code, reason);
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(1000, null);
            }
        });
    }

    @Override
    public boolean send(String text) {
        WebSocket ws = webSocket;
        if (ws == null) {
            return false;
        }
        // OkHttp 的 send 在发送队列满时返回 false；必须把结果交给上层，否则会静默丢消息。
        return ws.send(text);
    }

    @Override
    public void close() {
        WebSocket ws = webSocket;
        if (ws != null) {
            ws.close(1000, "client close");
            webSocket = null;
        }
    }
}
