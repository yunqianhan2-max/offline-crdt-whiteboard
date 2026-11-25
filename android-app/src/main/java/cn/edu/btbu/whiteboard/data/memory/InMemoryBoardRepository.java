package cn.edu.btbu.whiteboard.data.memory;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import cn.edu.btbu.whiteboard.data.BoardLimits;
import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.PayloadHashFunction;
import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.AckResult;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.FailedDraft;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RejectResult;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 纯内存实现，专供 <b>UI 先跑起来</b>（分工表“先把接口交李，画布可用内存数据开发”）。
 *
 * <p>行为与正式 Room 实现保持一致的关键点：</p>
 * <ul>
 *   <li>提交时在同一临界区里“分配 counter → 生成 opId/strokeId → 写 Outbox”，再回调
 *       {@code SAVED_LOCALLY}；回调前数据已落到内存，等价于“先落库再报已保存”。</li>
 *   <li>ACK 只清 Outbox 并合入已确认，重复 ACK 幂等；REJECT 原件搬进草稿。</li>
 *   <li>可见画面 = 已确认(S \ D) + 待发 ADD，剔除墓碑与待发 ERASE。</li>
 * </ul>
 *
 * <p><b>它不持久化</b>：进程死了就没了，也<b>不联网</b>。T03/T05/T09 必须在正式
 * Room 实现上验收，不要拿它过验收。</p>
 *
 * <p>线程安全：内部所有状态由一把锁保护，提交在单线程池执行，
 * 回调交给构造时传入的 {@code callbackExecutor}（Android 上传主线程执行器）。</p>
 */
public final class InMemoryBoardRepository implements BoardRepository {

    private final String deviceId;
    private final PayloadHashFunction payloadHashFunction;
    private final Executor callbackExecutor;
    private final ExecutorService worker;
    private final Object lock = new Object();

    private final Map<String, RoomState> states = new HashMap<>();
    private final Map<String, MutableLiveData<RoomUiState>> roomLiveData = new HashMap<>();
    private final Map<String, MutableLiveData<BoardSnapshot>> boardLiveData = new HashMap<>();
    private final Map<String, MutableLiveData<List<BoardUpdate>>> outboxLiveData = new HashMap<>();
    private final Map<String, MutableLiveData<List<FailedDraft>>> draftLiveData = new HashMap<>();

    /** device_meta.maxSeenCounter：本安装实例的全局单调计数。 */
    private long maxSeenCounter;
    private String openRoomId;
    private ConnectionState connectionState = ConnectionState.OFFLINE;
    private String lastErrorMessage;

    public InMemoryBoardRepository(String deviceId,
                                   PayloadHashFunction payloadHashFunction,
                                   Executor callbackExecutor) {
        if (deviceId == null || deviceId.isEmpty()) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        this.deviceId = deviceId;
        this.payloadHashFunction = payloadHashFunction;
        this.callbackExecutor = callbackExecutor;
        this.worker = Executors.newSingleThreadExecutor(runnable -> {
            Thread t = new Thread(runnable, "board-repo-memory");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 联调便捷构造：用临时摘要算法 + 直接执行回调（测试或纯 JVM 环境用）。
     * Android 上请自己传入主线程执行器，别让回调跑到后台线程。
     */
    public static InMemoryBoardRepository forPreview(String deviceId) {
        return new InMemoryBoardRepository(deviceId, new PreviewPayloadHasher(), Runnable::run);
    }

    @Override
    public String deviceId() {
        return deviceId;
    }

    // ---------------------------------------------------------------- 观察

    @Override
    public LiveData<RoomUiState> observeRoom(String roomId) {
        synchronized (lock) {
            MutableLiveData<RoomUiState> liveData = roomLiveData.get(roomId);
            if (liveData == null) {
                liveData = new MutableLiveData<>(buildUiState(roomState(roomId)));
                roomLiveData.put(roomId, liveData);
            }
            return liveData;
        }
    }

    @Override
    public LiveData<BoardSnapshot> observeBoard(String roomId) {
        synchronized (lock) {
            MutableLiveData<BoardSnapshot> liveData = boardLiveData.get(roomId);
            if (liveData == null) {
                liveData = new MutableLiveData<>(buildBoard(roomState(roomId)));
                boardLiveData.put(roomId, liveData);
            }
            return liveData;
        }
    }

    @Override
    public LiveData<List<BoardUpdate>> observeOutbox(String roomId) {
        synchronized (lock) {
            MutableLiveData<List<BoardUpdate>> liveData = outboxLiveData.get(roomId);
            if (liveData == null) {
                liveData = new MutableLiveData<>(sortedOutbox(roomState(roomId)));
                outboxLiveData.put(roomId, liveData);
            }
            return liveData;
        }
    }

    @Override
    public LiveData<List<FailedDraft>> observeFailedDrafts(String roomId) {
        synchronized (lock) {
            MutableLiveData<List<FailedDraft>> liveData = draftLiveData.get(roomId);
            if (liveData == null) {
                liveData = new MutableLiveData<>(new ArrayList<>(roomState(roomId).drafts));
                draftLiveData.put(roomId, liveData);
            }
            return liveData;
        }
    }

    // ------------------------------------------------------------ 房间生命周期

    @Override
    public void openRoom(String roomId) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("roomId 不能为空");
        }
        synchronized (lock) {
            openRoomId = roomId;
            roomState(roomId);
        }
        publish(roomId);
    }

    @Override
    public void closeRoom() {
        synchronized (lock) {
            openRoomId = null;
        }
    }

    // ------------------------------------------------------------ 提交本地动作

    @Override
    public void submitStroke(String roomId, PendingStroke stroke, SubmitCallback callback) {
        worker.execute(() -> {
            SubmitResult result;
            try {
                result = doSubmitStroke(roomId, stroke);
            } catch (RuntimeException e) {
                result = SubmitResult.failed("本机保存笔迹失败：" + e.getMessage(), e);
            }
            dispatch(callback, result);
        });
    }

    @Override
    public void submitErase(String roomId, Collection<String> strokeIds, SubmitCallback callback) {
        worker.execute(() -> {
            SubmitResult result;
            try {
                result = doSubmitErase(roomId, strokeIds);
            } catch (RuntimeException e) {
                result = SubmitResult.failed("本机保存擦除失败：" + e.getMessage(), e);
            }
            dispatch(callback, result);
        });
    }

    private SubmitResult doSubmitStroke(String roomId, PendingStroke stroke) {
        if (roomId == null || stroke == null || stroke.points().isEmpty()) {
            return SubmitResult.rejected(SubmitResult.Status.INVALID_INPUT, "笔迹没有采样点");
        }
        String publishRoom = null;
        SubmitResult result;
        synchronized (lock) {
            SubmitResult guard = guardForSubmit(roomId);
            if (guard != null) {
                return guard;
            }
            RoomState state = roomState(roomId);
            if (state.confirmed.size() + pendingAddCount(state) >= BoardLimits.MAX_ROOM_STROKES) {
                return SubmitResult.rejected(SubmitResult.Status.CAPACITY_EXCEEDED,
                        "房间已满（" + BoardLimits.MAX_ROOM_STROKES + " 笔）");
            }
            long counter = ++maxSeenCounter;
            String opId = BoardLimits.opId(deviceId, counter);
            // 协议要求 strokeId 是独立的随机 UUID，与 opId 不同；crdt-core 会校验 UUID 格式。
            String strokeId = UUID.randomUUID().toString();
            Stroke built = new Stroke(strokeId, deviceId, counter, stroke.color(), stroke.width(), stroke.points());
            if (estimateUpdateBytes(built) > BoardLimits.MAX_UPDATE_BYTES) {
                return SubmitResult.rejected(SubmitResult.Status.TOO_LARGE,
                        "单笔太大，超过 " + BoardLimits.MAX_UPDATE_BYTES + " 字节上限");
            }
            BoardUpdate update = BoardUpdate.add(roomId, opId, counter, built, null);
            update = update.withPayloadHash(payloadHashFunction.hash(update));
            state.outbox.put(opId, update);
            state.revision++;
            List<String> opIds = new ArrayList<>(1);
            opIds.add(opId);
            List<Long> counters = new ArrayList<>(1);
            counters.add(counter);
            result = SubmitResult.savedLocally(opIds, counters);
            publishRoom = roomId;
        }
        if (publishRoom != null) {
            publish(publishRoom);
        }
        return result;
    }

    private SubmitResult doSubmitErase(String roomId, Collection<String> strokeIds) {
        if (roomId == null || strokeIds == null || strokeIds.isEmpty()) {
            return SubmitResult.rejected(SubmitResult.Status.INVALID_INPUT, "擦除编号不能为空");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String id : strokeIds) {
            if (id == null || id.isEmpty()) {
                return SubmitResult.rejected(SubmitResult.Status.INVALID_INPUT, "擦除编号不能为空串");
            }
            ids.add(id);
        }
        String publishRoom = null;
        SubmitResult result;
        synchronized (lock) {
            SubmitResult guard = guardForSubmit(roomId);
            if (guard != null) {
                return guard;
            }
            RoomState state = roomState(roomId);
            Set<String> merged = new HashSet<>(state.tombstones);
            merged.addAll(ids);
            if (merged.size() > BoardLimits.MAX_ROOM_TOMBSTONES) {
                return SubmitResult.rejected(SubmitResult.Status.CAPACITY_EXCEEDED,
                        "墓碑数将超过上限（" + BoardLimits.MAX_ROOM_TOMBSTONES + " 个编号）");
            }
            List<String> batches = new ArrayList<>();
            List<Long> counters = new ArrayList<>();
            List<String> opIds = new ArrayList<>();
            List<String> all = new ArrayList<>(ids);
            for (int start = 0; start < all.size(); start += BoardLimits.MAX_ERASE_IDS_PER_OP) {
                int end = Math.min(start + BoardLimits.MAX_ERASE_IDS_PER_OP, all.size());
                List<String> batch = all.subList(start, end);
                long counter = ++maxSeenCounter;
                String opId = BoardLimits.opId(deviceId, counter);
                BoardUpdate update = BoardUpdate.erase(roomId, opId, counter, batch, null);
                update = update.withPayloadHash(payloadHashFunction.hash(update));
                state.outbox.put(opId, update);
                opIds.add(opId);
                counters.add(counter);
                batches.add(opId);
            }
            state.revision++;
            result = SubmitResult.savedLocally(opIds, counters);
            publishRoom = roomId;
        }
        if (publishRoom != null) {
            publish(publishRoom);
        }
        return result;
    }

    // ------------------------------------------------------------ 合并远端状态

    @Override
    public ApplyResult mergeRemoteUpdate(BoardUpdate update) {
        if (update == null) {
            return ApplyResult.INVALID;
        }
        boolean publishNeeded = false;
        synchronized (lock) {
            RoomState state = roomState(update.roomId());
            if (update.type() == OpType.ADD) {
                if (update.stroke() == null) {
                    return ApplyResult.INVALID;
                }
                if (!state.confirmed.containsKey(update.stroke().strokeId())
                        && state.confirmed.size() >= BoardLimits.MAX_ROOM_STROKES) {
                    return ApplyResult.CAPACITY_EXCEEDED;
                }
            }
            if (state.appliedOps.contains(update.opId())) {
                return ApplyResult.DUPLICATE;
            }
            if (update.type() == OpType.ADD) {
                state.confirmed.put(update.stroke().strokeId(), update.stroke());
            } else {
                if (state.tombstones.size() + update.erasedStrokeIds().size()
                        > BoardLimits.MAX_ROOM_TOMBSTONES) {
                    return ApplyResult.CAPACITY_EXCEEDED;
                }
                state.tombstones.addAll(update.erasedStrokeIds());
            }
            state.appliedOps.add(update.opId());
            maxSeenCounter = Math.max(maxSeenCounter, update.counter());
            state.revision++;
            publishNeeded = true;
        }
        if (publishNeeded) {
            publish(update.roomId());
        }
        return ApplyResult.APPLIED;
    }

    @Override
    public ApplyResult applySnapshot(RoomSnapshot snapshot) {
        if (snapshot == null || snapshot.roomId() == null) {
            return ApplyResult.INVALID;
        }
        if (snapshot.byteSize() > BoardLimits.MAX_SNAPSHOT_BYTES) {
            return ApplyResult.TOO_LARGE;
        }
        if (snapshot.strokes().size() > BoardLimits.MAX_ROOM_STROKES
                || snapshot.erasedStrokeIds().size() > BoardLimits.MAX_ROOM_TOMBSTONES) {
            return ApplyResult.CAPACITY_EXCEEDED;
        }
        boolean publishNeeded = false;
        synchronized (lock) {
            RoomState state = roomState(snapshot.roomId());
            state.confirmed.clear();
            for (Stroke stroke : snapshot.strokes()) {
                state.confirmed.put(stroke.strokeId(), stroke);
            }
            state.tombstones.clear();
            state.tombstones.addAll(snapshot.erasedStrokeIds());
            // 快照已含全部内容，缓冲回放靠并集幂等；清掉 opId 记录避免误判 DUPLICATE。
            state.appliedOps.clear();
            maxSeenCounter = Math.max(maxSeenCounter, snapshot.maxSeenCounter());
            state.initialized = true;
            state.revision++;
            publishNeeded = true;
        }
        if (publishNeeded) {
            publish(snapshot.roomId());
        }
        return ApplyResult.APPLIED;
    }

    // ------------------------------------------------------------ 处理确认

    @Override
    public AckResult handleAck(AckMessage ack) {
        if (ack == null) {
            return AckResult.NOT_PENDING;
        }
        boolean publishNeeded = false;
        AckResult result;
        synchronized (lock) {
            RoomState state = states.get(ack.roomId());
            if (state == null) {
                return AckResult.ROOM_MISMATCH;
            }
            BoardUpdate pending = state.outbox.get(ack.opId());
            if (pending == null) {
                return state.appliedOps.contains(ack.opId()) ? AckResult.DUPLICATE : AckResult.NOT_PENDING;
            }
            // 协议 ACK 只带 roomId + opId；只有对端带回校验值时才比对。
            if (ack.payloadHash() != null && pending.payloadHash() != null
                    && !pending.payloadHash().equals(ack.payloadHash())) {
                return AckResult.HASH_MISMATCH;
            }
            if (pending.type() == OpType.ADD) {
                state.confirmed.put(pending.stroke().strokeId(), pending.stroke());
            } else {
                state.tombstones.addAll(pending.erasedStrokeIds());
            }
            state.outbox.remove(ack.opId());
            state.appliedOps.add(ack.opId());
            state.revision++;
            result = AckResult.CONFIRMED;
            publishNeeded = true;
        }
        if (publishNeeded) {
            publish(ack.roomId());
        }
        return result;
    }

    @Override
    public RejectResult handleReject(RejectMessage reject) {
        if (reject == null) {
            return RejectResult.NOT_PENDING;
        }
        boolean publishNeeded = false;
        RejectResult result;
        synchronized (lock) {
            RoomState state = states.get(reject.roomId());
            if (state == null) {
                return RejectResult.ROOM_MISMATCH;
            }
            BoardUpdate pending = state.outbox.get(reject.opId());
            if (pending == null) {
                for (FailedDraft draft : state.drafts) {
                    if (draft.opId().equals(reject.opId())) {
                        return RejectResult.DUPLICATE;
                    }
                }
                return RejectResult.NOT_PENDING;
            }
            state.drafts.add(FailedDraft.of(pending, reject.code(), reject.reason(),
                    System.currentTimeMillis()));
            state.outbox.remove(reject.opId());
            state.revision++;
            result = RejectResult.DRAFTED;
            publishNeeded = true;
        }
        if (publishNeeded) {
            publish(reject.roomId());
        }
        return result;
    }

    @Override
    public void clearFailedDrafts(String roomId) {
        if (roomId == null) {
            return;
        }
        boolean publishNeeded = false;
        synchronized (lock) {
            RoomState state = states.get(roomId);
            if (state != null && !state.drafts.isEmpty()) {
                state.drafts.clear();
                publishNeeded = true;
            }
        }
        if (publishNeeded) {
            publish(roomId);
        }
    }

    // ------------------------------------------------------------ 同步层回灌

    @Override
    public void reportConnectionState(ConnectionState state) {
        if (state == null) {
            return;
        }
        String publishRoom = null;
        synchronized (lock) {
            connectionState = state;
            if (state == ConnectionState.ERROR) {
                lastErrorMessage = "同步会话已停止，正在重连";
            } else if (state == ConnectionState.READY) {
                lastErrorMessage = null;
            }
            publishRoom = openRoomId;
        }
        if (publishRoom != null) {
            publish(publishRoom);
        }
    }

    /** 释放后台线程（测试或页面销毁时调用）。 */
    public void shutdown() {
        worker.shutdownNow();
    }

    // ------------------------------------------------------------ 内部

    private SubmitResult guardForSubmit(String roomId) {
        if (!roomId.equals(openRoomId)) {
            return SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_OPEN, "房间未打开或已切换");
        }
        RoomState state = states.get(roomId);
        if (state == null || !state.initialized) {
            return SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_INITIALIZED,
                    "房间还没有完成首次快照，不能离线开写");
        }
        return null;
    }

    private RoomState roomState(String roomId) {
        RoomState state = states.get(roomId);
        if (state == null) {
            state = new RoomState(roomId);
            states.put(roomId, state);
        }
        return state;
    }

    private int pendingAddCount(RoomState state) {
        int count = 0;
        for (BoardUpdate update : state.outbox.values()) {
            if (update.type() == OpType.ADD) {
                count++;
            }
        }
        return count;
    }

    private static long estimateUpdateBytes(Stroke stroke) {
        // 规范编码里每个点两枚 float + 分隔符；这里只做上限拦截，不追求精确字节数。
        return 256L + (long) stroke.pointCount() * 12L;
    }

    private List<BoardUpdate> sortedOutbox(RoomState state) {
        List<BoardUpdate> updates = new ArrayList<>(state.outbox.values());
        updates.sort((a, b) -> Long.compare(a.counter(), b.counter()));
        return updates;
    }

    private BoardSnapshot buildBoard(RoomState state) {
        Set<String> hidden = new HashSet<>(state.tombstones);
        for (BoardUpdate update : state.outbox.values()) {
            if (update.type() == OpType.ERASE) {
                hidden.addAll(update.erasedStrokeIds());
            }
        }
        List<Stroke> visible = new ArrayList<>();
        for (Stroke stroke : state.confirmed.values()) {
            if (!hidden.contains(stroke.strokeId())) {
                visible.add(stroke);
            }
        }
        for (BoardUpdate update : state.outbox.values()) {
            if (update.type() == OpType.ADD
                    && !state.confirmed.containsKey(update.stroke().strokeId())
                    && !hidden.contains(update.stroke().strokeId())) {
                visible.add(update.stroke());
            }
        }
        visible.sort(Stroke.drawingOrder());
        return new BoardSnapshot(state.roomId, state.revision, state.initialized, visible);
    }

    private RoomUiState buildUiState(RoomState state) {
        return new RoomUiState(
                state.roomId,
                connectionState,
                state.initialized,
                state.outbox.size(),
                state.drafts.size(),
                maxSeenCounter,
                state.revision,
                lastErrorMessage);
    }

    private void publish(String roomId) {
        RoomUiState uiState;
        BoardSnapshot board;
        List<BoardUpdate> outbox;
        List<FailedDraft> drafts;
        synchronized (lock) {
            RoomState state = roomState(roomId);
            uiState = buildUiState(state);
            board = buildBoard(state);
            outbox = sortedOutbox(state);
            drafts = new ArrayList<>(state.drafts);
        }
        MutableLiveData<RoomUiState> room = roomLiveData.get(roomId);
        if (room != null) {
            room.postValue(uiState);
        }
        MutableLiveData<BoardSnapshot> boardData = boardLiveData.get(roomId);
        if (boardData != null) {
            boardData.postValue(board);
        }
        MutableLiveData<List<BoardUpdate>> outboxData = outboxLiveData.get(roomId);
        if (outboxData != null) {
            outboxData.postValue(outbox);
        }
        MutableLiveData<List<FailedDraft>> draftData = draftLiveData.get(roomId);
        if (draftData != null) {
            draftData.postValue(drafts);
        }
    }

    private void dispatch(SubmitCallback callback, SubmitResult result) {
        if (callback == null) {
            return;
        }
        callbackExecutor.execute(() -> callback.onSubmitted(result));
    }

    /** 单房间的本地状态，全部字段只在 {@link #lock} 内访问。 */
    private static final class RoomState {

        final String roomId;
        /** 已确认共享状态 S：strokeId → 笔迹。 */
        final Map<String, Stroke> confirmed = new HashMap<>();
        /** 擦除编号集合 D（墓碑）。 */
        final Set<String> tombstones = new HashSet<>();
        /** 待发操作 Outbox，按插入序。 */
        final Map<String, BoardUpdate> outbox = new LinkedHashMap<>();
        /** 失败草稿。 */
        final List<FailedDraft> drafts = new ArrayList<>();
        /** 本房间已应用过的 opId（远端 UPDATE 去重用）。 */
        final Set<String> appliedOps = new HashSet<>();
        boolean initialized;
        long revision;

        RoomState(String roomId) {
            this.roomId = roomId;
        }
    }
}
