package cn.edu.btbu.whiteboard.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 张02 · EndpointSmokeTest：用<b>真机</b>验证“手机 → 服务电脑”的连通性。
 *
 * <p>检查三件事（前置：孙06 的 {@code /healthz}、孙07 的 {@code /ws/board} 回显端点）：</p>
 * <ol>
 *   <li>{@code GET /healthz} 返回 200 且内容含 {@code UP}；</li>
 *   <li>WebSocket 能完成握手；</li>
 *   <li>发一条含中文的 JSON，能原样回显（dev-echo 配置）。</li>
 * </ol>
 *
 * <p>运行方式（服务地址由 instrumentation 参数传入，不要把 IP 写死在测试里）：</p>
 * <pre>
 * adb shell am instrument -w \
 *   -e baseUrl http://192.168.1.20:8080 \
 *   -e class cn.edu.btbu.whiteboard.sync.EndpointSmokeTest \
 *   cn.edu.btbu.whiteboard.test/androidx.test.runner.AndroidJUnitRunner
 * </pre>
 *
 * <p>每条断言都会把实际返回写进 {@code files/endpoint-smoke-*.log}，
 * 供张03 的 {@code docs/tests/mobile-connectivity.md} 引用（不靠回忆填记录）。</p>
 */
@RunWith(AndroidJUnit4.class)
public class EndpointSmokeTest {

    private static final String TAG = "EndpointSmoke";
    private static final String ARG_BASE_URL = "baseUrl";
    private static final String ARG_ROOM_ID = "roomId";
    private static final String HEALTH_PATH = "/healthz";
    private static final String WS_PATH = "/ws/board";

    @Test
    public void healthz_returns200AndUp() throws Exception {
        String baseUrl = baseUrl();
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build();

        Request request = new Request.Builder().url(baseUrl + HEALTH_PATH).get().build();
        try (Response response = client.newCall(request).execute()) {
            String body = response.body() == null ? "" : response.body().string();
            String evidence = "GET " + baseUrl + HEALTH_PATH
                    + "\nHTTP " + response.code()
                    + "\n" + body + "\n";
            writeEvidence("healthz", evidence);
            Log.i(TAG, evidence);

            assertEquals("探活应返回 200", 200, response.code());
            assertTrue("/healthz 内容应含 UP，实际: " + body, body.contains("UP"));
        }
    }

    @Test
    public void websocket_handshakeAndEcho() throws Exception {
        String baseUrl = baseUrl();
        String wsUrl = baseUrl.replaceFirst("^http", "ws") + WS_PATH;
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build();

        String payload = "{\"type\":\"UPDATE\",\"roomId\":\"" + roomId()
                + "\",\"note\":\"中文回显检查\"}";
        CountDownLatch echoed = new CountDownLatch(1);
        AtomicReference<String> received = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Request request = new Request.Builder().url(wsUrl).build();
        WebSocket webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(okhttp3.WebSocket ws, Response response) {
                Log.i(TAG, "WS onOpen: HTTP " + response.code());
                ws.send(payload);
            }

            @Override
            public void onMessage(okhttp3.WebSocket ws, String text) {
                received.set(text);
                echoed.countDown();
            }

            @Override
            public void onFailure(okhttp3.WebSocket ws, Throwable t, Response response) {
                failure.set(t);
                echoed.countDown();
            }

            @Override
            public void onClosing(okhttp3.WebSocket ws, int code, String reason) {
                ws.close(1000, null);
            }
        });

        try {
            boolean done = echoed.await(15, TimeUnit.SECONDS);
            String evidence = "WS " + wsUrl
                    + "\nsend: " + payload
                    + "\nreceive: " + received.get()
                    + "\nerror: " + (failure.get() == null ? "none" : failure.get())
                    + "\n";
            writeEvidence("websocket", evidence);
            Log.i(TAG, evidence);

            assertTrue("15 秒内未收到回显，检查服务地址与 /ws/board 是否启用 dev-echo", done);
            assertNotNull("WebSocket 失败: " + failure.get(), received.get());
            assertEquals("回显内容应与发送内容一致（含中文）", payload, received.get());
        } finally {
            webSocket.close(1000, "done");
            client.dispatcher().executorService().shutdown();
        }
    }

    // ------------------------------------------------------------ helpers

    private static String baseUrl() {
        Bundle args = InstrumentationRegistry.getArguments();
        String value = args.getString(ARG_BASE_URL);
        // 10.0.2.2 是模拟器访问宿主机回环地址的别名，方便没有真机时先跑通。
        String result = (value == null || value.isEmpty()) ? "http://10.0.2.2:8080" : value;
        return result.endsWith("/") ? result.substring(0, result.length() - 1) : result;
    }

    private static String roomId() {
        String value = InstrumentationRegistry.getArguments().getString(ARG_ROOM_ID);
        return (value == null || value.isEmpty()) ? "smoke-room" : value;
    }

    /** 把实际返回落到应用私有目录，作为张03 的证据来源。 */
    private static void writeEvidence(String name, String content) {
        try {
            File dir = InstrumentationRegistry.getInstrumentation()
                    .getTargetContext().getFilesDir();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File file = new File(dir, "endpoint-smoke-" + name + "-" + stamp + ".log");
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            }
            Log.i(TAG, "evidence: " + file.getAbsolutePath());
        } catch (Exception e) {
            Log.w(TAG, "写证据文件失败（不影响断言）", e);
        }
    }
}
