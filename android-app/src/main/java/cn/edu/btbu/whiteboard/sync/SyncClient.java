package cn.edu.btbu.whiteboard.sync;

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
 * 张16 · 会话客户端：建长连接 → 发 JOIN → 收并校验 SNAPSHOT → 交给 Repository 落库。
 *
 * <p>职责边界（方案 §1）：sync <b>只做协议与连接</b>，不写 UI、不碰画布；
 * 所有落库都通过 {@link BoardRepository}，所有连接态都通过
 * {@code reportConnectionState} 回灌，UI 只读仓库推送的 LiveData。</p>
 *
 * <h2>状态机（张16 范围内的最小闭环）</h2>
 * <pre>
 * IDLE → CONNECTING → JOIN_SENT/SYNCING → READY
 *                    ↘（失败）FAILED → 由张19 负责退避重连
 * </pre>
 *
 * <h2>处理顺序与线程</h2>
 * 连接回调可能来自任意线程；本类用<b>单线程队列</b>串行处理消息，
 * 保证「先快照、后增量」的到达顺序不会被并发打乱。旧连接代次（epoch）的回调一律丢弃。
 *
 * <h2>失败即停会话</h2>
 * 快照落库失败、增量落库失败（{@link ApplyResult#STORAGE_FAILED}）或 ACK 落库失败时，
 * 主动断开并把连接态置为 {@link ConnectionState#ERROR}，绝不“假装同步完成”（T12 的前提）。
 *
 * <p>重连退避、超时与旧会话清理属于张19，不在本类范围。</p>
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

    private final Object lock = new Object();
    private volatile int epoch;
    private volatile String roomId;
    private volatile State state = State.IDLE;
    private volatile String lastError;

    public SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl) {
        this(repository, transport, wsUrl, defaultHandler());
    }

    /** 包内可见：测试可注入同步执行器，让消息处理在调用线程上完成。 */
    SyncClient(BoardRepository repository, SyncTransport transport, String wsUrl, ExecutorService handler) {
        this.repository = repository;
        this.transport = transport;
        this.wsUrl = wsUrl;
        this.handler = handler;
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
                    String reason = error == null ? "连接失败" : error.getClass().getSimpleName() + ": " + error.getMessage();
                    handler.execute(() -> fail(myEpoch, detail == null ? reason : reason + " (" + detail + ")"));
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

    /** 主动结束会话：作废代次、断连接、释放线程，并把连接态置回离线。 */
    @Override
    public void close() {
        synchronized (lock) {
            epoch++;
            state = State.IDLE;
        }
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

    private void fail(int myEpoch, String reason) {
        synchronized (lock) {
            if (myEpoch != epoch) {
                return;
            }
            epoch++;              // 作废本代次，后续迟到回调全部丢弃
            state = State.FAILED;
            lastError = reason;
        }
        repository.reportConnectionState(ConnectionState.ERROR);
        transport.close();
    }
}
