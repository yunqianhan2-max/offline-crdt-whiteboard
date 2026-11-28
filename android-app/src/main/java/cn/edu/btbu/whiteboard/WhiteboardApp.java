package cn.edu.btbu.whiteboard;

import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.TimeUnit;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.RoomBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.sync.CrdtPayloadHasher;
import cn.edu.btbu.whiteboard.sync.RoomApi;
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
 * 默认 {@link #DEFAULT_SERVER_BASE_URL}（模拟器访问宿主机回环的别名）。
 * 真机联调时用 {@link #setServerBaseUrl(String)} 注入电脑的局域网地址，
 * 李16/李26 再从设置页或构建配置传入。
 */
public final class WhiteboardApp extends Application {

    /** 默认从模拟器访问宿主机。真机调试包可通过 Gradle 属性指定服务地址。 */
    public static final String DEFAULT_SERVER_BASE_URL = BuildConfig.WHITEBOARD_SERVER_URL;

    private PreviewRooms previewRooms;

    /** 回调统一回到主线程（Application 没有 Activity 的 runOnUiThread）。 */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private OkHttpClient httpClient;
    private BoardDatabase database;
    private BoardRepository boardRepository;
    private RoomApi roomApi;
    private volatile String serverBaseUrl = DEFAULT_SERVER_BASE_URL;

    @Override
    public void onCreate() {
        super.onCreate();
        previewRooms = new PreviewRooms(this);

        httpClient = new OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();

        database = BoardDatabase.getInstance(this);

        boardRepository = new RoomBoardRepository(
                database.boardDao(),
                database::runInTransaction,
                new CrdtPayloadHasher(),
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

    /** 联调时切换服务地址（真机用电脑局域网 IP）。 */
    public void setServerBaseUrl(String url) {
        String trimmed = url == null ? "" : url.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("服务地址不能为空");
        }
        this.serverBaseUrl = trimmed;
        this.roomApi = new RoomApi(httpClient, trimmed, this::runOnMain);
    }
}
