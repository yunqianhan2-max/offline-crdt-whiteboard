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
import cn.edu.btbu.whiteboard.sync.SyncClient;
import cn.edu.btbu.whiteboard.ui.PreviewRooms;
import okhttp3.OkHttpClient;

/**
 * 张14 · 应用装配入口：全 App 只创建一份数据库、Repository、OkHttpClient 和 RoomApi。
 *
 * <p>页面统一用 {@link #from(Context)} 取依赖，<b>不要各自 new</b>：
 * Repository 持有单线程写队列，多份实例会破坏“分配计数 + 写待发”的串行性。</p>
 *
 * <h2>交给李康的登记方式</h2>
 * 在 {@code android-app/src/main/AndroidManifest.xml} 的 {@code <application>} 上加：
 * <pre>
 * android:name=".WhiteboardApp"
 * </pre>
 * 没有这一行时 {@link #from(Context)} 会抛出明确异常，而不是静默拿到空依赖。
 *
 * <h2>服务地址</h2>
 * 默认连接团队公网服务。局域网或本机联调通过 Gradle 属性
 * {@code whiteboardServerUrl} 指定服务地址。
 */
public final class WhiteboardApp extends Application {

    /** 构建时选定的服务地址。 */
    public static final String DEFAULT_SERVER_BASE_URL = BuildConfig.WHITEBOARD_SERVER_URL;

    private static final String PREFS_NAME = "whiteboard";
    private static final String KEY_SERVER_BASE_URL = "server_base_url";

    private PreviewRooms previewRooms;

    /** 回调统一回到主线程（Application 没有 Activity 的 runOnUiThread）。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private OkHttpClient httpClient;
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

        httpClient = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();

        database = BoardDatabase.getInstance(this);

        boardRepository = new RoomBoardRepository(
                database.boardDao(),
                database::runInTransaction,
                new CanonicalUpdateHasher(),
                this::runOnMain);

        roomApi = new RoomApi(httpClient, serverBaseUrl, this::runOnMain);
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

    /**
     * 给李康：按当前服务地址建一个会话客户端。
     *
     * <p>同一个房间只用一个实例；切房调用 {@link SyncClient#open(String)} 会开新代次，
     * 旧连接的回调自动作废。</p>
     */
    public SyncClient createSyncClient() {
        return new SyncClient(boardRepository, new OkHttpSyncTransport(), syncUrl());
    }

    /**
     * 张18：进房时挂上网络监听，网络一恢复就立刻重连（跳过退避等待）。
     *
     * <p>返回的 Runnable 必须在离开房间时调用，撤销监听——否则网络回调会打到已关闭的会话上。</p>
     *
     * <pre>
     * Runnable detach = app.attachNetworkMonitoring(syncClient);
     * // ... 离开白板页
     * detach.run();
     * </pre>
     */
    public Runnable attachNetworkMonitoring(SyncClient client) {
        NetworkMonitor monitor = networkMonitor();
        monitor.start(new NetworkMonitor.Listener() {
            @Override
            public void onNetworkAvailable() {
                client.reconnectNow();
            }

            @Override
            public void onNetworkLost() {
                // 丢网时不用主动做什么：发送失败会触发 SyncClient 的退避重连。
            }
        });
        return monitor::stop;
    }

    public NetworkMonitor networkMonitor() {
        if (networkMonitor == null) {
            networkMonitor = new NetworkMonitor(this);
        }
        return networkMonitor;
    }

    /** http(s)://host:port → ws(s)://host:port/ws/board */
    private String syncUrl() {
        String base = serverBaseUrl;
        String ws;
        if (base.startsWith("https://")) {
            ws = "wss://" + base.substring("https://".length());
        } else if (base.startsWith("http://")) {
            ws = "ws://" + base.substring("http://".length());
        } else {
            ws = base;
        }
        return ws + "/ws/board";
    }

    /** 联调时切换服务地址（真机用电脑局域网 IP）；会持久化，重启后仍生效。 */
    public void setServerBaseUrl(String url) {
        String trimmed = url == null ? "" : url.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("服务地址不能为空");
        }
        this.serverBaseUrl = trimmed;
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_SERVER_BASE_URL, trimmed)
                .apply();
        this.roomApi = new RoomApi(httpClient, trimmed, this::runOnMain);
    }

    public void resetServerBaseUrl() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().remove(KEY_SERVER_BASE_URL).apply();
        serverBaseUrl = DEFAULT_SERVER_BASE_URL;
        roomApi = new RoomApi(httpClient, serverBaseUrl, this::runOnMain);
    }

    /** 读取上次保存的服务地址；没有就用构建期默认值。 */
    private String loadServerBaseUrl() {
        String saved = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(KEY_SERVER_BASE_URL, null);
        if (saved == null || saved.trim().isEmpty()) {
            return DEFAULT_SERVER_BASE_URL;
        }
        return saved.trim();
    }
}
