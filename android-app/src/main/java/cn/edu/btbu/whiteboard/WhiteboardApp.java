package cn.edu.btbu.whiteboard;

import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.TimeUnit;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.CanonicalUpdateHasher;
import cn.edu.btbu.whiteboard.data.RoomBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.sync.NetworkMonitor;
import cn.edu.btbu.whiteboard.sync.OkHttpSyncTransport;
import cn.edu.btbu.whiteboard.sync.RoomApi;
import cn.edu.btbu.whiteboard.sync.RoomAccess;
import cn.edu.btbu.whiteboard.sync.SyncClient;
import cn.edu.btbu.whiteboard.ui.PreviewRooms;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** Application-wide dependencies for persistence and room synchronization. */
public final class WhiteboardApp extends Application {

    /** 构建时选定的服务地址。 */
    public static final String DEFAULT_SERVER_BASE_URL = BuildConfig.WHITEBOARD_SERVER_URL;

    private static final String PREFS_NAME = "whiteboard";
    private static final String KEY_SERVER_BASE_URL = "server_base_url";

    private PreviewRooms previewRooms;

    /** 回调统一回到主线程（Application 没有 Activity 的 runOnUiThread）。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private OkHttpClient httpClient;
    private RoomAccess roomAccess;
    private OkHttpClient webSocketClient;
    private BoardDatabase database;
    private BoardRepository boardRepository;
    private RoomApi roomApi;
    private NetworkMonitor networkMonitor;
    private volatile String serverBaseUrl = DEFAULT_SERVER_BASE_URL;

    @Override
    public void onCreate() {
        super.onCreate();
        previewRooms = new PreviewRooms(this);

        // 服务地址：优先用上次保存的值（真机/第三方模拟器都要换成局域网 IP）
        serverBaseUrl = loadServerBaseUrl();

        OkHttpClient baseClient = new OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();

        roomAccess = new RoomAccess(baseClient);
        httpClient = baseClient.newBuilder().addInterceptor(roomAccess).build();
        webSocketClient = httpClient.newBuilder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
        networkMonitor = new NetworkMonitor(this);
        database = BoardDatabase.getInstance(this);

        boardRepository = new RoomBoardRepository(
                database.boardDao(),
                database::runInTransaction,
                new CanonicalUpdateHasher(),
                this::runOnMain);

        roomApi = roomApiFor(serverBaseUrl);
    }

    /** 把任务投递到主线程。 */
    private void runOnMain(Runnable command) {
        mainHandler.post(command);
    }

    /** 取全 App 唯一的装配入口。 */
    public static WhiteboardApp from(Context context) {
        Context application = context.getApplicationContext();
        if (application instanceof WhiteboardApp) {
            return (WhiteboardApp) application;
        }
        throw new IllegalStateException(
                "WhiteboardApp 未登记：请在 AndroidManifest 的 <application> 上添加 android:name=\".WhiteboardApp\"");
    }

    public BoardRepository boardRepository() {
        return boardRepository;
    }

    public PreviewRooms previewRooms() {
        return previewRooms;
    }

    public RoomApi roomApi() {
        return roomApi;
    }

    public OkHttpClient httpClient() {
        return httpClient;
    }

    public BoardDatabase database() {
        return database;
    }

    public String serverBaseUrl() {
        return serverBaseUrl;
    }

    public void rememberRoomCode(String room, String code) {
        roomAccess.rememberCode(serverBaseUrl, room, code);
    }

    private RoomApi roomApiFor(String origin) {
        return new RoomApi(httpClient, origin, this::runOnMain, room -> roomAccess.rememberRoom(origin, room));
    }

    public SyncClient createSyncClient(String root) {
        return new SyncClient(boardRepository, new OkHttpSyncTransport(webSocketClient, root),
                syncUrl(serverBaseUrl));
    }

    public Runnable attachNetworkMonitoring(SyncClient client) {
        return networkMonitor.subscribe(client::reconnectNow);
    }

    static String syncUrl(String baseUrl) {
        String base = normalizeServerBaseUrl(baseUrl);
        return "ws" + base.substring("http".length()) + "/ws/board";
    }

    static String normalizeServerBaseUrl(String url) {
        String value = url == null ? "" : url.trim();
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        HttpUrl parsed = lower.startsWith("http://") || lower.startsWith("https://")
                ? HttpUrl.parse(value) : null;
        if (parsed == null || !parsed.encodedPath().matches("/+")
                || parsed.query() != null || parsed.fragment() != null
                || !parsed.username().isEmpty() || !parsed.password().isEmpty()) {
            throw new IllegalArgumentException("Expected an HTTP(S) server origin");
        }
        String normalized = parsed.toString();
        return normalized.substring(0, normalized.indexOf('/', normalized.indexOf("://") + 3));
    }

    private static String allowedServerBaseUrl(String url) {
        String origin = normalizeServerBaseUrl(url);
        if (origin.startsWith("http://")
                && (!BuildConfig.DEBUG || !android.security.NetworkSecurityPolicy.getInstance()
                        .isCleartextTrafficPermitted(HttpUrl.get(origin).host()))) {
            throw new IllegalArgumentException("此版本仅允许连接 HTTPS 服务或构建时配置的调试地址");
        }
        return origin;
    }

    public void setServerBaseUrl(String url) {
        String trimmed = allowedServerBaseUrl(url);
        this.serverBaseUrl = trimmed;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_SERVER_BASE_URL, trimmed)
                .apply();
        this.roomApi = roomApiFor(trimmed);
    }

    public void resetServerBaseUrl() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().remove(KEY_SERVER_BASE_URL).apply();
        serverBaseUrl = normalizeServerBaseUrl(DEFAULT_SERVER_BASE_URL);
        roomApi = roomApiFor(serverBaseUrl);
    }

    /** 读取上次保存的服务地址；没有就用构建期默认值。 */
    private String loadServerBaseUrl() {
        String saved = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(KEY_SERVER_BASE_URL, null);
        try {
            return allowedServerBaseUrl(saved);
        } catch (IllegalArgumentException invalidSavedAddress) {
            return normalizeServerBaseUrl(DEFAULT_SERVER_BASE_URL);
        }
    }
}
