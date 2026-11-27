package cn.edu.btbu.whiteboard.sync;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 * 张16 + 张17 · 会话客户端：建长连接 → JOIN → 收快照 → 落库 → 补发待发队列。
 *
 * <p>职责边界（方案 §1）：sync <b>只做协议与连接</b>，不写 UI、不碰画布；
 * 所有落库都通过 {@link BoardRepository}，连接态通过 {@code reportConnectionState} 回灌。</p>
 *
 * <h2>状态机</h2>
 * <pre>
 * IDLE → CONNECTING → JOIN_SENT/SYNCING → READY → （补发待发，持续跟随新操作）
 *                    ↘（失败）FAILED → 由张19 负责退避重连
 * </pre>
 *
 * <h2>张17：待发队列怎么发</h2>
 * <ol>
 *   <li>快照落库成功（READY）后订阅 {@code repository.observeOutbox(roomId)}；</li>
 *   <li>订阅会立刻推送当前队列，按 <b>counter 升序</b>逐条发送（仓库已排好序）；</li>
 *   <li>之后本地每产生一条新操作，同一条订阅会再次推送，新的 opId 立即发出；</li>
 *   <li>同一次会话内每个 opId 只发一次（{@code sentOpIds}），重连开新会话时清空重发——
 *       服务端按 opId 幂等，重发安全（T06）。</li>
 * </ol>
 *
 * <h2>线程</h2>
 * 连接回调可能来自任意线程，消息处理走单线程队列保证「先快照、后增量」；
 * LiveData 的订阅/退订必须回到主线程，通过注入的执行器完成。旧代次回调一律丢弃。
 *
 * <h2>失败即停会话</h2>
 * 快照/增量/ACK 落库失败、或发送失败时主动断开并置 {@link ConnectionState#ERROR}，
 * 绝不“假装同步完成”（T12）。退避重连与超时属于张19。
 */
public final class SyncClient implements AutoCloseable {

    /** 会话状态，仅用于调试面板与测试断言。 */
    public enum State {
        IDLE,
        CONNECTING,
        JOIN_SENT,
        SYNCING,
        READY,
        FAILED
    }

    private final BoardRepository repository;
    private final SyncTransport transport;
    private final String wsUrl;
    private final ExecutorService handler;
    private final Executor mainExecutor;

    private final Object lock = new Object();
    private volatile int epoch;
    private volatile String roomId;
    private volatile State state = State.IDLE;
    private volatile String lastError;

    /** 本会话已发出过的 opId；重连（新会话）时清空。 */
    private final Set<String> sentOpIds = ConcurrentHashMap.newKeySet();

    private volatile LiveData<List<BoardUpdate>> outbox;
    private volatile Observer<List<BoardUpdate>> outboxObserver;

    public SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl) {
        this(repository, transport, wsUrl, defaultHandler(), new Handler(Looper.getMainLooper())::post);
    }

    /** 包内可见：测试可注入同步执行器，让消息处理在调用线程上完成。 */
    SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl, ExecutorService handler) {
        this(repository, transport, wsUrl, handler, Runnable::run);
    }

    SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl,
               ExecutorService handler, Executor mainExecutor) {
        this.repository = repository;
        this.transport = transport;
        this.wsUrl = wsUrl;
        this.handler = handler;
        this.mainExecutor = mainExecutor;
    }

    private static ExecutorService defaultHandler() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sync-client");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 加入房间并建立会话；每次调用都会开启新代次，旧代次回调作废。 */
    public void open(String roomId) {
        final int myEpoch;
        synchronized (lock) {
            myEpoch = ++epoch;
            this.roomId = roomId;
            this.state = State.CONNECTING;
            this.lastError = null;
        }
        stopFlushing();
        sentOpIds.clear();
        repository.openRoom(roomId);
        repository.reportConnectionState(ConnectionState.CONNECTING);
        transport.connect(wsUrl, new SyncTransport.Listener() {
            @Override
            public void onOpen() {
                if (isCurrent(myEpoch)) {
                    handler.execute(() -> sendJoin(myEpoch));
                }
            }

            @Override
            public void onMessage(String text) {
                if (isCurrent(myEpoch)) {
                    handler.execute(() -> handleMessage(text, myEpoch));
                }
            }

            @Override
            public void onFailure(Throwable error, String detail) {
                if (isCurrent(myEpoch)) {
                    String reason = error == null ? "连接失败"
                            : error.getClass().getSimpleName() + ": " + error.getMessage();
                    handler.execute(() -> fail(myEpoch,
                            detail == null ? reason : reason + " (" + detail + ")"));
                }
            }

            @Override
            public void onClosed(int code, String reason) {
                if (isCurrent(myEpoch)) {
                    handler.execute(() -> fail(myEpoch, "连接被关闭: " + code + " " + reason));
                }
            }
        });
    }

    /** 主动结束会话：作废代次、退订待发、断连接、释放线程，并把连接态置回离线。 */
    @Override
    public void close() {
        synchronized (lock) {
            epoch++;
            state = State.IDLE;
        }
        stopFlushing();
        transport.close();
        handler.shutdownNow();
        repository.reportConnectionState(ConnectionState.OFFLINE);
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

    // ------------------------------------------------------------ 内部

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
            transport.send(ProtocolCodec.encodeJoin(roomId, deviceId));
            state = State.SYNCING;
        } catch (ProtocolException e) {
            fail(myEpoch, "发送 JOIN 失败: " + e.getMessage());
        } catch (RuntimeException e) {
            fail(myEpoch, "发送 JOIN 失败: " + e.getMessage());
        }
    }

    private void handleMessage(String text, int myEpoch) {
        if (!isCurrent(myEpoch)) {
            return;
        }
        try {
            String type = ProtocolCodec.messageType(text);
            switch (type) {
                case ProtocolCodec.TYPE_SNAPSHOT:
                    handleSnapshot(text);
                    break;
                case ProtocolCodec.TYPE_UPDATE:
                    handleUpdate(text);
                    break;
                case ProtocolCodec.TYPE_ACK:
                    handleAck(text);
                    break;
                case ProtocolCodec.TYPE_REJECT:
                    handleReject(text);
                    break;
                case ProtocolCodec.TYPE_ERROR:
                    lastError = ProtocolCodec.decodeErrorMessage(text);
                    break;
                default:
                    // 未知类型按协议忽略，不打断会话。
                    break;
            }
        } catch (ProtocolException e) {
            lastError = "丢弃非法报文: " + e.getMessage();
        } catch (RuntimeException e) {
            fail(myEpoch, "处理消息异常: " + e.getMessage());
        }
    }

    private void handleSnapshot(String text) throws ProtocolException {
        RoomSnapshot snapshot = ProtocolCodec.decodeSnapshot(text);
        ApplyResult result = repository.applySnapshot(snapshot);
        if (result == ApplyResult.APPLIED) {
            state = State.READY;
            repository.reportConnectionState(ConnectionState.READY);
            startFlushing();
        } else {
            fail(epoch, "快照落库失败: " + result);
        }
    }

    private void handleUpdate(String text) throws ProtocolException {
        BoardUpdate update = ProtocolCodec.decodeUpdate(text);
        ApplyResult result = repository.mergeRemoteUpdate(update);
        if (result == ApplyResult.STORAGE_FAILED) {
            fail(epoch, "增量落库失败，停会话重拉快照");
        }
    }

    private void handleAck(String text) throws ProtocolException {
        AckMessage ack = ProtocolCodec.decodeAck(text);
        AckResult result = repository.handleAck(ack);
        if (result == AckResult.STORAGE_FAILED) {
            fail(epoch, "ACK 落库失败，待发保留");
        }
    }

    private void handleReject(String text) throws ProtocolException {
        RejectMessage reject = ProtocolCodec.decodeReject(text);
        RejectResult result = repository.handleReject(reject);
        if (result == RejectResult.STORAGE_FAILED) {
            fail(epoch, "拒绝记录落库失败，待发保留");
        }
    }

    // ------------------------------------------------------------ 张17：补发待发队列

    /** 订阅待发队列：订阅时立刻推送现有队列，之后每条新操作也会被推送。 */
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
            };
            LiveData<List<BoardUpdate>> liveData = repository.observeOutbox(currentRoom);
            outbox = liveData;
            outboxObserver = observer;
            liveData.observeForever(observer);
        });
    }

    /** 退订待发队列；LiveData 的 removeObserver 必须在主线程。 */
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
        if (!sentOpIds.add(update.opId())) {
            return;   // 本会话已发过，等 ACK 或重连
        }
        try {
            transport.send(ProtocolCodec.encodeUpdate(update));
        } catch (ProtocolException e) {
            lastError = "待发操作编码失败（已跳过）: " + update.opId() + " " + e.getMessage();
        } catch (RuntimeException e) {
            sentOpIds.remove(update.opId());
            fail(epoch, "发送待发操作失败: " + e.getMessage());
        }
    }

    private boolean isCurrentRoom(String candidateRoom) {
        return candidateRoom != null && candidateRoom.equals(roomId);
    }

    private void fail(int myEpoch, String reason) {
        synchronized (lock) {
            if (myEpoch != epoch) {
                return;
            }
            epoch++;              // 作废本代次，后续迟到回调全部丢弃
            state = State.FAILED;
            lastError = reason;
        }
        stopFlushing();
        repository.reportConnectionState(ConnectionState.ERROR);
        transport.close();
    }
}
