package cn.edu.btbu.whiteboard.sync;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.AckResult;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RejectResult;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;

/**
 * 会话客户端：连接 → JOIN → 快照 → 补发，断线后按退避重连。
 *
 * <p>职责边界（方案 §1）：sync 只做协议与连接；落库全部走 {@link BoardRepository}，
 * 连接态通过 {@code reportConnectionState} 回灌，UI 只读 LiveData。</p>
 *
 * <h2>状态机</h2>
 * <pre>
 * IDLE → CONNECTING → SYNCING → READY
 *            ↑            │（失败/超时/缓冲溢出）
 *            └── RECONNECTING（指数退避 + 抖动，上限 30s）
 * 用户关房或网络监听调用 close() → IDLE / FAILED（不再自动重连）
 * </pre>
 *
 * <h2>待发补发</h2>
 * 快照落库后订阅 {@code observeOutbox}，按 counter 升序补发，之后新操作即时发送；
 * 同会话每个 opId 只发一次，重连开新会话清空重发（服务端按 opId 幂等）。
 *
 * <h2>超时与缓冲</h2>
 * <ul>
 *   <li><b>快照超时</b>：JOIN 后 {@code snapshotTimeoutMillis} 内没收到可落库的快照 → 重连；</li>
 *   <li><b>ACK 超时</b>：发出待发后 {@code ackTimeoutMillis} 仍未清空 → 重连补发；</li>
 *   <li><b>快照前缓冲</b>：READY 之前到达的 UPDATE 先进有界 FIFO（200 条 / 2 MiB），
 *       快照 APPLIED 后按到达顺序重放；溢出则停会话重拉快照（T12 的做法）；</li>
 *   <li><b>旧会话</b>：每次连接尝试都开新代次（epoch），旧回调一律丢弃。</li>
 * </ul>
 */
public final class SyncClient implements AutoCloseable {

    /** 会话状态，供调试面板与测试断言。 */
    public enum State {
        IDLE,
        CONNECTING,
        JOIN_SENT,
        SYNCING,
        READY,
        RECONNECTING,
        FAILED
    }

    private static final int MAX_BUFFERED_MESSAGES = 200;
    private static final long MAX_BUFFERED_BYTES = 2L * 1024 * 1024;
    private static final long SNAPSHOT_TIMEOUT_MILLIS = 10_000L;
    private static final long ACK_TIMEOUT_MILLIS = 15_000L;

    private java.util.function.Consumer<String> roomNotices = notice -> {};

    public void onRoomNotice(java.util.function.Consumer<String> listener) {
        roomNotices = listener;
    }

    private void notifyRoom(String type, int myEpoch) {
        mainExecutor.execute(() -> {
            if (isCurrent(myEpoch) && state == State.READY) roomNotices.accept(type);
        });
    }

    private final BoardRepository repository;
    private final SyncTransport transport;
    private final String wsUrl;
    private final ExecutorService handler;
    private final Executor mainExecutor;
    private final Scheduler scheduler;
    private final ReconnectPolicy reconnectPolicy;
    private final long snapshotTimeoutMillis;
    private final long ackTimeoutMillis;

    private final Object lock = new Object();
    private volatile int epoch;
    private volatile String roomId;
    private volatile State state = State.IDLE;
    private volatile String lastError;
    private volatile boolean closing;
    private int attempts;

    /** 本会话已发出过的 opId；重连（新会话）时清空。 */
    private final Set<String> sentOpIds = ConcurrentHashMap.newKeySet();

    private volatile LiveData<List<BoardUpdate>> outbox;
    private volatile Observer<List<BoardUpdate>> outboxObserver;

    /** 快照到达前的增量缓冲（受 lock 保护）。 */
    private final List<String> buffered = new ArrayList<>();
    private long bufferedBytes;

    private volatile Scheduler.Handle reconnectHandle;
    private volatile Scheduler.Handle snapshotTimeoutHandle;
    private volatile Scheduler.Handle ackTimeoutHandle;

    public SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl) {
        this(repository, transport, wsUrl,
                defaultHandler(),
                new Handler(Looper.getMainLooper())::post,
                new ExecutorScheduler(),
                ReconnectPolicy.defaults(),
                SNAPSHOT_TIMEOUT_MILLIS,
                ACK_TIMEOUT_MILLIS);
    }

    /** 包内可见：测试注入同步执行器（调度器仍为真实实现）。 */
    SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl, ExecutorService handler) {
        this(repository, transport, wsUrl, handler, Runnable::run, new ExecutorScheduler(),
                ReconnectPolicy.defaults(), SNAPSHOT_TIMEOUT_MILLIS, ACK_TIMEOUT_MILLIS);
    }

    /** 包内可见：测试可完全控制调度器、退避策略与超时。 */
    SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl,
               ExecutorService handler, Executor mainExecutor, Scheduler scheduler,
               ReconnectPolicy reconnectPolicy, long snapshotTimeoutMillis, long ackTimeoutMillis) {
        this.repository = repository;
        this.transport = transport;
        this.wsUrl = wsUrl;
        this.handler = handler;
        this.mainExecutor = mainExecutor;
        this.scheduler = scheduler;
        this.reconnectPolicy = reconnectPolicy;
        this.snapshotTimeoutMillis = snapshotTimeoutMillis;
        this.ackTimeoutMillis = ackTimeoutMillis;
    }

    private static ExecutorService defaultHandler() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sync-client");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ------------------------------------------------------------ 生命周期

    /** 加入房间：开新代次并立即连接；重复调用会重置退避与缓冲。 */
    public void open(String roomId) {
        synchronized (lock) {
            this.roomId = roomId;
            this.closing = false;
            this.attempts = 0;
            this.lastError = null;
        }
        cancelTimers();
        stopFlushing();
        clearBuffer();
        attemptConnect();
    }

    /**
     * 网络恢复时由 {@link NetworkMonitor} 调用——跳过退避立即重连。
     * 已经 READY 时不打扰现有连接。
     */
    public void reconnectNow() {
        synchronized (lock) {
            if (closing || state == State.READY || state == State.CONNECTING) {
                return;
            }
            attempts = 0;
        }
        cancelTimers();
        stopFlushing();
        clearBuffer();
        transport.close();
        attemptConnect();
    }

    /** 结束会话：不再自动重连，释放定时器与订阅。 */
    @Override
    public void close() {
        synchronized (lock) {
            closing = true;
            epoch++;
            state = State.IDLE;
        }
        cancelTimers();
        stopFlushing();
        clearBuffer();
        transport.close();
        onHandler(() -> { });   // 让已排队的消息先落地
        handler.shutdownNow();
        repository.reportConnectionState(roomId, ConnectionState.OFFLINE);
    }

    public State state() {
        return state;
    }

    public String lastError() {
        return lastError;
    }

    public String roomId() {
        return roomId;
    }

    // ------------------------------------------------------------ 连接

    private void attemptConnect() {
        final int myEpoch;
        synchronized (lock) {
            if (closing) {
                return;
            }
            myEpoch = ++epoch;
            state = State.CONNECTING;
        }
        sentOpIds.clear();
        repository.openRoom(roomId);
        repository.reportConnectionState(roomId, ConnectionState.CONNECTING);
        transport.connect(wsUrl, new SyncTransport.Listener() {
            @Override
            public void onOpen() {
                if (isCurrent(myEpoch)) {
                    onHandler(() -> sendJoin(myEpoch));
                }
            }

            @Override
            public void onMessage(String text) {
                if (isCurrent(myEpoch)) {
                    onHandler(() -> handleMessage(text, myEpoch));
                }
            }

            @Override
            public void onFailure(Throwable error, String detail) {
                if (isCurrent(myEpoch)) {
                    String reason = error == null ? "连接失败"
                            : error.getClass().getSimpleName() + ": " + error.getMessage();
                    onHandler(() -> sessionFailed(myEpoch,
                            detail == null ? reason : reason + " (" + detail + ")"));
                }
            }

            @Override
            public void onClosed(int code, String reason) {
                if (isCurrent(myEpoch)) {
                    onHandler(() -> sessionFailed(myEpoch, "连接被关闭: " + code + " " + reason));
                }
            }
        });
        scheduleSnapshotTimeout(myEpoch);
    }

    private boolean isCurrent(int candidateEpoch) {
        synchronized (lock) {
            return candidateEpoch == epoch;
        }
    }

    private void sendJoin(int myEpoch) {
        if (!isCurrent(myEpoch)) {
            return;
        }
        try {
            String deviceId = repository.deviceId();
            if (!transport.send(ProtocolCodec.encodeJoin(roomId, deviceId))) {
                sessionFailed(myEpoch, "JOIN 未发出，稍后重连");
                return;
            }
            state = State.SYNCING;
        } catch (ProtocolException e) {
            sessionFailed(myEpoch, "发送 JOIN 失败: " + e.getMessage());
        } catch (RuntimeException e) {
            sessionFailed(myEpoch, "发送 JOIN 失败: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 消息

    private void handleMessage(String text, int myEpoch) {
        if (!isCurrent(myEpoch)) {
            return;
        }
        try {
            String type = ProtocolCodec.messageType(text);
            switch (type) {
                case ProtocolCodec.TYPE_SNAPSHOT:
                    handleSnapshot(text, myEpoch);
                    break;
                case ProtocolCodec.TYPE_UPDATE:
                    handleUpdate(text, myEpoch);
                    break;
                case ProtocolCodec.TYPE_ACK:
                    handleAck(text, myEpoch);
                    break;
                case ProtocolCodec.TYPE_REJECT:
                    handleReject(text, myEpoch);
                    break;
                case ProtocolCodec.TYPE_ERROR:
                    lastError = ProtocolCodec.decodeErrorMessage(text);
                    break;
                case "OBJECTS_CHANGED":
                case "PAGES_CHANGED":
                case "ROOM_META_CHANGED":
                case "VISITS_CHANGED":
                    notifyRoom(type, myEpoch);
                    break;
                default:
                    // 未知类型按协议忽略，不打断会话。
                    break;
            }
        } catch (ProtocolException e) {
            lastError = "丢弃非法报文: " + e.getMessage();
        } catch (RuntimeException e) {
            sessionFailed(myEpoch, "处理消息异常: " + e.getMessage());
        }
    }

    private void handleSnapshot(String text, int myEpoch) throws ProtocolException {
        RoomSnapshot snapshot = ProtocolCodec.decodeSnapshot(text);
        ApplyResult result = repository.applySnapshot(snapshot);
        if (result != ApplyResult.APPLIED) {
            sessionFailed(myEpoch, "快照落库失败: " + result);
            return;
        }
        cancelSnapshotTimeout();
        synchronized (lock) {
            attempts = 0;
            state = State.READY;
        }
        repository.reportConnectionState(roomId, ConnectionState.READY);
        notifyRoom("RESYNC", myEpoch);
        replayBuffered(myEpoch);
        startFlushing();
    }

    private void handleUpdate(String text, int myEpoch) throws ProtocolException {
        if (state != State.READY) {
            bufferUpdate(text, myEpoch);
            return;
        }
        applyUpdate(text, myEpoch);
    }

    private void applyUpdate(String text, int myEpoch) throws ProtocolException {
        BoardUpdate update = ProtocolCodec.decodeUpdate(text);
        ApplyResult result = repository.mergeRemoteUpdate(update);
        if (result == ApplyResult.STORAGE_FAILED) {
            sessionFailed(myEpoch, "增量落库失败，停会话重拉快照");
        }
    }

    private void handleAck(String text, int myEpoch) throws ProtocolException {
        AckMessage ack = ProtocolCodec.decodeAck(text);
        AckResult result = repository.handleAck(ack);
        if (result == AckResult.STORAGE_FAILED) {
            sessionFailed(myEpoch, "ACK 落库失败，待发保留");
            return;
        }
        // 收到一条 ACK 不代表队列空了：把仍未发出的待发补一遍，再看要不要撤看门狗。
        flushOutboxNow(myEpoch);
    }

    private void handleReject(String text, int myEpoch) throws ProtocolException {
        RejectMessage reject = ProtocolCodec.decodeReject(text);
        RejectResult result = repository.handleReject(reject);
        if (result == RejectResult.STORAGE_FAILED) {
            sessionFailed(myEpoch, "拒绝记录落库失败，待发保留");
        }
    }

    // ------------------------------------------------------------ 快照前缓冲

    private void bufferUpdate(String text, int myEpoch) {
        int bytes = text.getBytes(StandardCharsets.UTF_8).length;
        boolean overflow;
        synchronized (lock) {
            overflow = buffered.size() >= MAX_BUFFERED_MESSAGES
                    || bufferedBytes + bytes > MAX_BUFFERED_BYTES;
            if (!overflow) {
                buffered.add(text);
                bufferedBytes += bytes;
            }
        }
        if (overflow) {
            sessionFailed(myEpoch, "快照到达前的增量缓冲溢出，停会话重拉快照");
        }
    }

    private void replayBuffered(int myEpoch) {
        List<String> copy;
        synchronized (lock) {
            copy = new ArrayList<>(buffered);
            buffered.clear();
            bufferedBytes = 0;
        }
        for (String text : copy) {
            if (!isCurrent(myEpoch)) {
                return;
            }
            try {
                applyUpdate(text, myEpoch);
            } catch (ProtocolException e) {
                lastError = "丢弃缓冲中的非法报文: " + e.getMessage();
            }
        }
    }

    private void clearBuffer() {
        synchronized (lock) {
            buffered.clear();
            bufferedBytes = 0;
        }
    }

    // ------------------------------------------------------------ 补发待发

    private void startFlushing() {
        final String currentRoom = roomId;
        mainExecutor.execute(() -> {
            if (!isCurrentRoom(currentRoom) || state != State.READY) {
                return;
            }
            Observer<List<BoardUpdate>> observer = updates -> {
                if (updates == null) {
                    return;
                }
                for (BoardUpdate update : updates) {
                    sendIfNeeded(update);
                }
                if (updates.isEmpty()) {
                    cancelAckTimeout();
                } else {
                    // 队列里还有没确认的，看门狗必须留着，否则剩下的会一直待发
                    scheduleAckTimeout(epoch);
                }
            };
            LiveData<List<BoardUpdate>> liveData = repository.observeOutbox(currentRoom);
            outbox = liveData;
            outboxObserver = observer;
            liveData.observeForever(observer);
        });
    }

    private void stopFlushing() {
        LiveData<List<BoardUpdate>> liveData = outbox;
        Observer<List<BoardUpdate>> observer = outboxObserver;
        outbox = null;
        outboxObserver = null;
        if (liveData != null && observer != null) {
            mainExecutor.execute(() -> liveData.removeObserver(observer));
        }
    }

    private void sendIfNeeded(BoardUpdate update) {
        if (update == null || !isCurrentRoom(update.roomId()) || state != State.READY) {
            return;
        }
        if (sentOpIds.contains(update.opId())) {
            return;   // 本会话已经成功发出，等 ACK 或重连
        }
        try {
            String text = ProtocolCodec.encodeUpdate(update);
            if (transport.send(text)) {
                sentOpIds.add(update.opId());
            } else {
                // 通道忙/已断：绝不能标记成“已发”，否则这一笔会一直待发。
                // 保留在待发里，由 ACK 看门狗触发重连后重发。
                lastError = "待发操作未发出，等待重试: " + update.opId();
            }
            scheduleAckTimeout(epoch);
        } catch (ProtocolException e) {
            lastError = "待发操作编码失败（已跳过）: " + update.opId() + " " + e.getMessage();
        } catch (RuntimeException e) {
            sessionFailed(epoch, "发送待发操作失败: " + e.getMessage());
        }
    }

    /**
     * 立刻把待发队列里尚未发出的操作补发一遍。
     *
     * <p>不依赖 LiveData 的再次推送：收到 ACK 后主动扫一次，避免「只确认了第一笔、
     * 剩下两笔卡在待发」这种漏发（LiveData postValue 会合并中间值）。</p>
     */
    private void flushOutboxNow(int myEpoch) {
        if (!isCurrent(myEpoch) || state != State.READY) {
            return;
        }
        LiveData<List<BoardUpdate>> liveData = outbox;
        List<BoardUpdate> pending = liveData == null ? null : liveData.getValue();
        if (pending == null) {
            return;
        }
        for (BoardUpdate update : pending) {
            sendIfNeeded(update);
        }
        if (pending.isEmpty()) {
            cancelAckTimeout();
        } else {
            scheduleAckTimeout(myEpoch);
        }
    }

    private boolean isCurrentRoom(String candidateRoom) {
        return candidateRoom != null && candidateRoom.equals(roomId);
    }

    // ------------------------------------------------------------ 超时看门狗

    private void scheduleSnapshotTimeout(int myEpoch) {
        cancelSnapshotTimeout();
        snapshotTimeoutHandle = scheduler.schedule(() -> onHandler(() -> {
            if (isCurrent(myEpoch) && state != State.READY) {
                sessionFailed(myEpoch, "等待快照超时");
            }
        }), snapshotTimeoutMillis);
    }

    private void scheduleAckTimeout(int myEpoch) {
        if (ackTimeoutHandle != null) {
            return;
        }
        ackTimeoutHandle = scheduler.schedule(() -> onHandler(() -> {
            ackTimeoutHandle = null;
            if (isCurrent(myEpoch) && state == State.READY && hasPendingOps()) {
                sessionFailed(myEpoch, "ACK 超时，重连补发");
            }
        }), ackTimeoutMillis);
    }

    private boolean hasPendingOps() {
        LiveData<List<BoardUpdate>> liveData = outbox;
        if (liveData == null) {
            return false;
        }
        List<BoardUpdate> value = liveData.getValue();
        return value != null && !value.isEmpty();
    }

    private void cancelSnapshotTimeout() {
        Scheduler.Handle handle = snapshotTimeoutHandle;
        snapshotTimeoutHandle = null;
        if (handle != null) {
            handle.cancel();
        }
    }

    private void cancelAckTimeout() {
        Scheduler.Handle handle = ackTimeoutHandle;
        ackTimeoutHandle = null;
        if (handle != null) {
            handle.cancel();
        }
    }

    private void cancelTimers() {
        cancelSnapshotTimeout();
        cancelAckTimeout();
        Scheduler.Handle reconnect = reconnectHandle;
        reconnectHandle = null;
        if (reconnect != null) {
            reconnect.cancel();
        }
    }

    // ------------------------------------------------------------ 失败与重连

    /**
     * 会话失败：作废当前代次、清空缓冲、断连接。
     * 未主动关闭时进入 RECONNECTING 并按退避重连；否则停在 FAILED。
     */
    private void sessionFailed(int myEpoch, String reason) {
        boolean reconnect;
        synchronized (lock) {
            if (myEpoch != epoch) {
                return;
            }
            epoch++;                 // 旧代次的迟到回调全部丢弃
            lastError = reason;
            reconnect = !closing;
            state = reconnect ? State.RECONNECTING : State.FAILED;
        }
        cancelTimers();
        stopFlushing();
        clearBuffer();
        transport.close();
        repository.reportConnectionState(roomId, ConnectionState.CONNECTING);
        if (reconnect) {
            scheduleReconnect();
        } else {
            repository.reportConnectionState(roomId, ConnectionState.ERROR);
        }
    }

    private void scheduleReconnect() {
        int attempt;
        synchronized (lock) {
            attempt = attempts++;
        }
        long delay = reconnectPolicy.delayFor(attempt);
        reconnectHandle = scheduler.schedule(() -> {
            if (!closing) {
                onHandler(this::attemptConnect);
            }
        }, delay);
    }

    /** handler 可能已经在 close() 里关闭，投递失败就丢弃。 */
    private void onHandler(Runnable task) {
        try {
            handler.execute(task);
        } catch (RejectedExecutionException ignored) {
            // 会话已结束
        }
    }
}
