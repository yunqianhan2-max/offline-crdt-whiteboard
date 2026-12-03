package cn.edu.btbu.whiteboard.sync;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 基于 OkHttp 的 WebSocket 实现（张16 的正式通道）。
 *
 * <p>只做传输：连上 {@code ws://host:port/ws/board}、转发文本、把失败原样上报。
 * 协议校验与状态机都在 {@link SyncClient} 里。</p>
 *
 * <p><b>注意</b>：{@code android-app/build.gradle} 需要在 {@code implementation}
 * 里加上 {@code com.squareup.okhttp3:okhttp:3.14.9}（当前只在 androidTest 里声明过），
 * 否则主源码编不过。</p>
 */
public final class OkHttpSyncTransport implements SyncTransport {

    private final OkHttpClient client;
    private volatile WebSocket webSocket;

    public OkHttpSyncTransport() {
        this(new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)   // 长连接不设读超时
                .pingInterval(20, TimeUnit.SECONDS)
                .build());
    }

    OkHttpSyncTransport(OkHttpClient client) {
        this.client = client;
    }

    @Override
    public void connect(String url, Listener listener) {
        Request request = new Request.Builder().url(url).build();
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
