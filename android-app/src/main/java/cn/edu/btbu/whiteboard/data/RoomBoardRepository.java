package cn.edu.btbu.whiteboard.data;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import cn.edu.btbu.whiteboard.data.db.BoardDao;
import cn.edu.btbu.whiteboard.data.db.DeviceMetaEntity;
import cn.edu.btbu.whiteboard.data.db.FailedDraftEntity;
import cn.edu.btbu.whiteboard.data.db.OutboxEntity;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeTombstoneEntity;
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

/**
 * 张12 起 · Room 真实实现：把 {@link BoardRepository} 落在 SQLite 上。
 *
 * <p>核心约束（方案 p7，三条事务边界）：</p>
 * <ol>
 *   <li><b>提交编辑</b>：同事务内“读 device_meta → 占号 counter → 生成 opId → 写 outbox”，
 *       事务提交后才回调“已保存到本机”。</li>
 *   <li><b>收到 ACK</b>：同事务内“按 roomId + opId 定位待发 → 合入已确认 → 删 outbox”；查不到 pending 即幂等返回。</li>
 *   <li><b>永久 REJECT</b>：同事务内“搬进 failed_draft → 删 outbox”，内容原样保留。</li>
 * </ol>
 *
 * <p>可见画面由 {@link #observeBoard} 派生：已确认笔迹 S 去掉墓碑 D，再叠加尚未确认的待发 ADD，
 * 最后按 counter → deviceId → strokeId 排序。UI 不做集合运算。</p>
 *
 * <p>刷新策略：仓库是<b>唯一的写入口</b>，所以每次写操作后主动从库重读并推送 LiveData，
 * 不需要再挂一层 Room 的可观察查询（那会让同一个房间被多份观察者重复计算）。</p>
 *
 * <p>不在主线程做数据库读写：所有写走单线程池，读回也在这条线程上，
 * 保证“写—读—推”顺序与提交顺序一致。</p>
 */
public final class RoomBoardRepository implements BoardRepository {

    private static final Pattern LEGACY_STROKE_ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:[1-9][0-9]{0,18}");

    private final BoardDao dao;
    private final TransactionRunner transactions;
    private final PayloadHashFunction payloadHashFunction;
    private final Executor callbackExecutor;
    private final ExecutorService io;

    private final Map<String, MutableLiveData<RoomUiState>> roomStates = new ConcurrentHashMap<>();
    private final Map<String, MutableLiveData<BoardSnapshot>> boards = new ConcurrentHashMap<>();
    private final Map<String, MutableLiveData<List<BoardUpdate>>> outboxes = new ConcurrentHashMap<>();
    private final Map<String, MutableLiveData<List<FailedDraft>>> drafts = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> revisions = new ConcurrentHashMap<>();

    private final Object lock = new Object();
    private volatile String deviceId;
    private volatile String openRoomId;
    private volatile ConnectionState connectionState = ConnectionState.OFFLINE;
    private volatile String lastErrorMessage;

    /**
     * @param dao                本地库 DAO
     * @param transactions       事务边界（正式实现传 {@code database::runInTransaction}）
     * @param payloadHashFunction 规范摘要，正式实现必须用 crdt-core 的 CanonicalCodec 适配
     * @param callbackExecutor   提交回调的执行器（Android 传主线程执行器）
     */
    public RoomBoardRepository(BoardDao dao,
                               TransactionRunner transactions,
                               PayloadHashFunction payloadHashFunction,
                               Executor callbackExecutor) {
        this(dao, transactions, payloadHashFunction, callbackExecutor, defaultIo());
    }

    /** 包内可见：测试可注入同步执行器，让“写—读—推”在调用线程上完成，便于断言。 */
    RoomBoardRepository(BoardDao dao,
                        TransactionRunner transactions,
                        PayloadHashFunction payloadHashFunction,
                        Executor callbackExecutor,
                        ExecutorService io) {
        this.dao = dao;
        this.transactions = transactions;
        this.payloadHashFunction = payloadHashFunction;
        this.callbackExecutor = callbackExecutor;
        this.io = io;
    }

    private static ExecutorService defaultIo() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "board-repo-room");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ---------------------------------------------------------------- 设备

    /**
     * 本安装实例的 deviceId。
     *
     * <p>首次调用会在事务里生成随机 UUID 并写入 device_meta（方案 p4）。
     * 因为会读库，<b>请在后台线程首次调用</b>（张14 的 Application 启动流程就是这么做的）。</p>
     */
    @Override
    public String deviceId() {
        String cached = deviceId;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            if (deviceId == null) {
                ensureDeviceMeta();
            }
            return deviceId;
        }
    }

    private DeviceMetaEntity ensureDeviceMeta() {
        AtomicReference<DeviceMetaEntity> holder = new AtomicReference<>();
        transactions.run(() -> {
            DeviceMetaEntity meta = dao.anyDeviceMeta();
            if (meta == null) {
                meta = new DeviceMetaEntity(UUID.randomUUID().toString(), 0L, System.currentTimeMillis());
                dao.upsertDeviceMeta(meta);
            }
            holder.set(meta);
            deviceId = meta.deviceId;
        });
        return holder.get();
    }

    // ---------------------------------------------------------------- 观察

    @Override
    public LiveData<RoomUiState> observeRoom(String roomId) {
        MutableLiveData<RoomUiState> liveData = roomStates.computeIfAbsent(roomId,
                id -> new MutableLiveData<>(emptyUiState(id)));
        triggerRefresh(roomId);
        return liveData;
    }

    @Override
    public LiveData<BoardSnapshot> observeBoard(String roomId) {
        MutableLiveData<BoardSnapshot> liveData = boards.computeIfAbsent(roomId,
                id -> new MutableLiveData<>(new BoardSnapshot(id, 0L, false, new ArrayList<>())));
        triggerRefresh(roomId);
        return liveData;
    }

    @Override
    public LiveData<List<BoardUpdate>> observeOutbox(String roomId) {
        MutableLiveData<List<BoardUpdate>> liveData = outboxes.computeIfAbsent(roomId,
                id -> new MutableLiveData<>(new ArrayList<>()));
        triggerRefresh(roomId);
        return liveData;
    }

    @Override
    public LiveData<List<FailedDraft>> observeFailedDrafts(String roomId) {
        MutableLiveData<List<FailedDraft>> liveData = drafts.computeIfAbsent(roomId,
                id -> new MutableLiveData<>(new ArrayList<>()));
        triggerRefresh(roomId);
        return liveData;
    }

    // ------------------------------------------------------------ 房间生命周期

    @Override
    public void openRoom(String roomId) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("roomId 不能为空");
        }
        openRoomId = roomId;
        io.execute(() -> {
            ensureDeviceMeta();
            transactions.run(() -> {
                RoomEntity room = dao.findRoom(roomId);
                if (room == null) {
                    dao.upsertRoom(new RoomEntity(roomId, null, false, System.currentTimeMillis()));
                } else {
                    dao.touchRoom(roomId, System.currentTimeMillis());
                }
            });
            refresh(roomId);
        });
    }

    @Override
    public void closeRoom() {
        openRoomId = null;
    }

    // ------------------------------------------------------------ 提交本地动作

    @Override
    public void submitStroke(String roomId, PendingStroke stroke, SubmitCallback callback) {
        io.execute(() -> dispatch(callback, doSubmitStroke(roomId, stroke)));
    }

    @Override
    public void submitErase(String roomId, Collection<String> strokeIds, SubmitCallback callback) {
        io.execute(() -> dispatch(callback, doSubmitErase(roomId, strokeIds)));
    }

    private SubmitResult doSubmitStroke(String roomId, PendingStroke stroke) {
        if (roomId == null || stroke == null || stroke.points().isEmpty()) {
            return SubmitResult.rejected(SubmitResult.Status.INVALID_INPUT, "笔迹没有采样点");
        }
        if (!roomId.equals(openRoomId)) {
            return SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_OPEN, "房间未打开或已切换");
        }
        AtomicReference<SubmitResult> result = new AtomicReference<>();
        try {
            transactions.run(() -> {
                RoomEntity room = dao.findRoom(roomId);
                if (room == null || !room.initialized) {
                    result.set(SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_INITIALIZED,
                            "房间还没有完成首次快照，不能离线开写"));
                    return;
                }
                if (dao.strokeCount(roomId) + outboxAddCount(roomId) >= BoardLimits.MAX_ROOM_STROKES) {
                    result.set(SubmitResult.rejected(SubmitResult.Status.CAPACITY_EXCEEDED,
                            "房间已满（" + BoardLimits.MAX_ROOM_STROKES + " 笔）"));
                    return;
                }
                DeviceMetaEntity meta = requireMeta();
                long counter = meta.maxSeenCounter + 1L;
                dao.updateMaxSeenCounter(meta.deviceId, counter);
                String opId = BoardLimits.opId(meta.deviceId, counter);
                // 协议要求：strokeId 是每一笔独立的随机 UUID，与 opId 不同（见 docs/fixtures/add-stroke.json）。
                // crdt-core 的 BoardIds.uuid 会校验它；写成 "设备:计数" 会被服务端整条拒收。
                String strokeId = UUID.randomUUID().toString();
                Stroke built = new Stroke(strokeId, meta.deviceId, counter,
                        stroke.color(), stroke.width(), stroke.points());
                BoardUpdate update = BoardUpdate.add(roomId, opId, counter, built, null);
                update = update.withPayloadHash(payloadHashFunction.hash(update));
                dao.upsertOutbox(OutboxEntity.from(update, System.currentTimeMillis()));
                result.set(SubmitResult.savedLocally(
                        java.util.Collections.singletonList(opId),
                        java.util.Collections.singletonList(counter)));
            });
        } catch (RuntimeException e) {
            return SubmitResult.failed("本机保存笔迹失败：" + e.getMessage(), e);
        }
        refresh(roomId);
        return result.get();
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
        if (!roomId.equals(openRoomId)) {
            return SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_OPEN, "房间未打开或已切换");
        }
        AtomicReference<SubmitResult> result = new AtomicReference<>();
        try {
            transactions.run(() -> {
                RoomEntity room = dao.findRoom(roomId);
                if (room == null || !room.initialized) {
                    result.set(SubmitResult.rejected(SubmitResult.Status.ROOM_NOT_INITIALIZED,
                            "房间还没有完成首次快照，不能离线开写"));
                    return;
                }
                Set<String> merged = new HashSet<>(tombstoneIds(roomId));
                merged.addAll(ids);
                if (merged.size() > BoardLimits.MAX_ROOM_TOMBSTONES) {
                    result.set(SubmitResult.rejected(SubmitResult.Status.CAPACITY_EXCEEDED,
                            "墓碑数将超过上限（" + BoardLimits.MAX_ROOM_TOMBSTONES + " 个编号）"));
                    return;
                }
                DeviceMetaEntity meta = requireMeta();
                List<String> all = new ArrayList<>(ids);
                List<String> opIds = new ArrayList<>();
                List<Long> counters = new ArrayList<>();
                for (int start = 0; start < all.size(); start += BoardLimits.MAX_ERASE_IDS_PER_OP) {
                    int end = Math.min(start + BoardLimits.MAX_ERASE_IDS_PER_OP, all.size());
                    long counter = ++meta.maxSeenCounter;
                    dao.updateMaxSeenCounter(meta.deviceId, counter);
                    String opId = BoardLimits.opId(meta.deviceId, counter);
                    BoardUpdate update = BoardUpdate.erase(roomId, opId, counter, all.subList(start, end), null);
                    update = update.withPayloadHash(payloadHashFunction.hash(update));
                    dao.upsertOutbox(OutboxEntity.from(update, System.currentTimeMillis()));
                    opIds.add(opId);
                    counters.add(counter);
                }
                result.set(SubmitResult.savedLocally(opIds, counters));
            });
        } catch (RuntimeException e) {
            return SubmitResult.failed("本机保存擦除失败：" + e.getMessage(), e);
        }
        refresh(roomId);
        return result.get();
    }

    // ------------------------------------------------------------ 合并远端状态

    @Override
    public ApplyResult mergeRemoteUpdate(BoardUpdate update) {
        if (update == null) {
            return ApplyResult.INVALID;
        }
        AtomicReference<ApplyResult> result = new AtomicReference<>(ApplyResult.APPLIED);
        try {
            transactions.run(() -> {
                RoomEntity room = dao.findRoom(update.roomId());
                if (room == null) {
                    result.set(ApplyResult.INVALID);
                    return;
                }
                if (update.type() == OpType.ADD) {
                    Stroke stroke = update.stroke();
                    if (stroke == null) {
                        result.set(ApplyResult.INVALID);
                        return;
                    }
                    if (dao.findStroke(update.roomId(), stroke.strokeId()) != null) {
                        result.set(ApplyResult.DUPLICATE);
                        return;
                    }
                    if (dao.strokeCount(update.roomId()) >= BoardLimits.MAX_ROOM_STROKES) {
                        result.set(ApplyResult.CAPACITY_EXCEEDED);
                        return;
                    }
                    dao.upsertStroke(StrokeEntity.from(update.roomId(), stroke, System.currentTimeMillis()));
                } else {
                    List<String> fresh = new ArrayList<>();
                    for (String id : update.erasedStrokeIds()) {
                        if (dao.findTombstone(update.roomId(), id) == null) {
                            fresh.add(id);
                        }
                    }
                    if (fresh.isEmpty()) {
                        result.set(ApplyResult.DUPLICATE);
                        return;
                    }
                    if (dao.tombstoneCount(update.roomId()) + fresh.size() > BoardLimits.MAX_ROOM_TOMBSTONES) {
                        result.set(ApplyResult.CAPACITY_EXCEEDED);
                        return;
                    }
                    List<StrokeTombstoneEntity> entities = new ArrayList<>(fresh.size());
                    for (String id : fresh) {
                        entities.add(new StrokeTombstoneEntity(update.roomId(), id,
                                update.opId(), System.currentTimeMillis()));
                    }
                    dao.insertTombstones(entities);
                }
                advanceCounter(update.counter());
            });
        } catch (RuntimeException e) {
            return ApplyResult.STORAGE_FAILED;
        }
        refresh(update.roomId());
        return result.get();
    }

    @Override
    public ApplyResult applySnapshot(RoomSnapshot snapshot) {
        if (snapshot == null || snapshot.roomId() == null || snapshot.roomId().isEmpty()) {
            return ApplyResult.INVALID;
        }
        if (snapshot.byteSize() > BoardLimits.MAX_SNAPSHOT_BYTES) {
            return ApplyResult.TOO_LARGE;
        }
        if (snapshot.strokes().size() > BoardLimits.MAX_ROOM_STROKES
                || snapshot.erasedStrokeIds().size() > BoardLimits.MAX_ROOM_TOMBSTONES) {
            return ApplyResult.CAPACITY_EXCEEDED;
        }
        try {
            transactions.run(() -> {
                RoomEntity room = dao.findRoom(snapshot.roomId());
                if (room == null) {
                    room = new RoomEntity(snapshot.roomId(), null, false, System.currentTimeMillis());
                }
                dao.upsertRoom(room);
                long now = System.currentTimeMillis();
                List<StrokeEntity> strokes = new ArrayList<>(snapshot.strokes().size());
                for (Stroke stroke : snapshot.strokes()) {
                    strokes.add(StrokeEntity.from(snapshot.roomId(), stroke, now));
                }
                List<StrokeTombstoneEntity> tombstones =
                        new ArrayList<>(snapshot.erasedStrokeIds().size());
                for (String id : snapshot.erasedStrokeIds()) {
                    tombstones.add(new StrokeTombstoneEntity(snapshot.roomId(), id, null, now));
                }
                dao.replaceConfirmed(snapshot.roomId(), strokes, tombstones);
                // 落库成功才置 initialized（方案 p6）；这一步与替换在同一事务里。
                dao.setRoomInitialized(snapshot.roomId(), true);
                advanceCounter(snapshot.maxSeenCounter());
            });
        } catch (RuntimeException e) {
            return ApplyResult.STORAGE_FAILED;
        }
        refresh(snapshot.roomId());
        return ApplyResult.APPLIED;
    }

    // ------------------------------------------------------------ 处理确认

    @Override
    public AckResult handleAck(AckMessage ack) {
        if (ack == null) {
            return AckResult.NOT_PENDING;
        }
        AtomicReference<AckResult> result = new AtomicReference<>(AckResult.NOT_PENDING);
        try {
            transactions.run(() -> {
                OutboxEntity pending = dao.findOutbox(ack.roomId(), ack.opId());
                if (pending == null) {
                    result.set(AckResult.DUPLICATE);
                    return;
                }
                BoardUpdate update = pending.toBoardUpdate();
                if (update.type() == OpType.ADD) {
                    dao.upsertStroke(StrokeEntity.from(ack.roomId(), update.stroke(),
                            System.currentTimeMillis()));
                } else {
                    List<StrokeTombstoneEntity> entities = new ArrayList<>();
                    for (String id : update.erasedStrokeIds()) {
                        entities.add(new StrokeTombstoneEntity(ack.roomId(), id,
                                update.opId(), System.currentTimeMillis()));
                    }
                    dao.insertTombstones(entities);
                }
                dao.deleteOutbox(ack.roomId(), ack.opId());
                result.set(AckResult.CONFIRMED);
            });
        } catch (RuntimeException e) {
            return AckResult.STORAGE_FAILED;
        }
        refresh(ack.roomId());
        return result.get();
    }

    @Override
    public RejectResult handleReject(RejectMessage reject) {
        if (reject == null) {
            return RejectResult.NOT_PENDING;
        }
        AtomicReference<RejectResult> result = new AtomicReference<>(RejectResult.NOT_PENDING);
        try {
            transactions.run(() -> {
                OutboxEntity pending = dao.findOutbox(reject.roomId(), reject.opId());
                if (pending == null) {
                    result.set(dao.findFailedDraft(reject.roomId(), reject.opId()) != null
                            ? RejectResult.DUPLICATE : RejectResult.NOT_PENDING);
                    return;
                }
                BoardUpdate update = pending.toBoardUpdate();
                dao.upsertFailedDraft(FailedDraftEntity.from(update, reject.code(), reject.reason(),
                        System.currentTimeMillis()));
                dao.deleteOutbox(reject.roomId(), reject.opId());
                result.set(RejectResult.DRAFTED);
            });
        } catch (RuntimeException e) {
            return RejectResult.STORAGE_FAILED;
        }
        refresh(reject.roomId());
        return result.get();
    }

    @Override
    public void clearFailedDrafts(String roomId) {
        if (roomId == null) {
            return;
        }
        try {
            transactions.run(() -> dao.clearFailedDrafts(roomId));
        } catch (RuntimeException e) {
            return;
        }
        refresh(roomId);
    }

    // ------------------------------------------------------------ 同步层回灌

    @Override
    public void reportConnectionState(ConnectionState state) {
        if (state == null) {
            return;
        }
        connectionState = state;
        if (state == ConnectionState.ERROR) {
            lastErrorMessage = "同步会话已停止，正在重连";
        } else if (state == ConnectionState.READY) {
            lastErrorMessage = null;
        }
        String roomId = openRoomId;
        if (roomId != null) {
            refresh(roomId);
        }
    }

    /** 释放后台线程（页面销毁或测试结束时用）。 */
    public void shutdown() {
        io.shutdownNow();
    }

    // ------------------------------------------------------------ 内部

    private DeviceMetaEntity requireMeta() {
        DeviceMetaEntity meta = dao.anyDeviceMeta();
        if (meta == null) {
            meta = new DeviceMetaEntity(UUID.randomUUID().toString(), 0L, System.currentTimeMillis());
            dao.upsertDeviceMeta(meta);
        }
        deviceId = meta.deviceId;
        return meta;
    }

    /** 本地计数只增不减：收到远端或快照的更大计数时追上，避免重启后撞号。 */
    private void advanceCounter(long seenCounter) {
        DeviceMetaEntity meta = dao.anyDeviceMeta();
        if (meta == null) {
            dao.upsertDeviceMeta(new DeviceMetaEntity(
                    deviceId == null ? UUID.randomUUID().toString() : deviceId,
                    seenCounter, System.currentTimeMillis()));
            return;
        }
        if (seenCounter > meta.maxSeenCounter) {
            dao.updateMaxSeenCounter(meta.deviceId, seenCounter);
        }
    }

    private int outboxAddCount(String roomId) {
        int count = 0;
        for (OutboxEntity entity : dao.outbox(roomId)) {
            if (OpType.ADD.wireName().equals(entity.type)) {
                count++;
            }
        }
        return count;
    }

    private Set<String> tombstoneIds(String roomId) {
        Set<String> ids = new HashSet<>();
        for (StrokeTombstoneEntity tombstone : dao.tombstones(roomId)) {
            ids.add(tombstone.strokeId);
        }
        return ids;
    }

    private void triggerRefresh(String roomId) {
        io.execute(() -> refresh(roomId));
    }

    private void readPendingUpdates(String roomId, List<BoardUpdate> outbox) {
        transactions.run(() -> {
            for (OutboxEntity entity : dao.outbox(roomId)) {
                BoardUpdate update;
                try {
                    update = entity.toBoardUpdate();
                } catch (RuntimeException e) {
                    lastErrorMessage = "待发载荷损坏：" + entity.opId;
                    continue;
                }
                BoardUpdate upgraded = upgradeLegacyStrokeIds(update);
                if (upgraded != update) {
                    upgraded = upgraded.withPayloadHash(payloadHashFunction.hash(upgraded));
                    entity.payloadJson = OutboxEntity.encodePayload(upgraded);
                    entity.payloadHash = upgraded.payloadHash();
                    dao.upsertOutbox(entity);
                }
                outbox.add(upgraded);
            }
        });
    }

    private static BoardUpdate upgradeLegacyStrokeIds(BoardUpdate update) {
        if (update.type() == OpType.ADD) {
            Stroke stroke = update.stroke();
            String id = upgradeLegacyStrokeId(stroke.strokeId());
            if (id.equals(stroke.strokeId())) {
                return update;
            }
            Stroke upgraded = new Stroke(id, stroke.deviceId(), stroke.counter(),
                    stroke.color(), stroke.width(), stroke.points());
            return BoardUpdate.add(update.roomId(), update.opId(), update.counter(), upgraded, null);
        }
        List<String> targets = new ArrayList<>(update.erasedStrokeIds().size());
        boolean changed = false;
        for (String id : update.erasedStrokeIds()) {
            String upgraded = upgradeLegacyStrokeId(id);
            targets.add(upgraded);
            changed |= !upgraded.equals(id);
        }
        return changed ? BoardUpdate.erase(update.roomId(), update.opId(), update.counter(), targets, null) : update;
    }

    private static String upgradeLegacyStrokeId(String id) {
        if (!LEGACY_STROKE_ID.matcher(id).matches()) {
            return id;
        }
        // 旧 ID 不能通过 v1 校验。稳定映射保证 ADD 和引用它的 ERASE 得到同一个 UUID。
        byte[] name = ("whiteboard-v1-legacy-stroke:" + id).getBytes(StandardCharsets.UTF_8);
        return UUID.nameUUIDFromBytes(name).toString();
    }

    /** 从库里重读并推送四个 LiveData；由单线程池串行执行，保证顺序。 */
    private void refresh(String roomId) {
        RoomEntity room;
        List<StrokeEntity> strokeEntities;
        List<BoardUpdate> outbox = new ArrayList<>();
        List<FailedDraftEntity> draftEntities;
        Set<String> tombstones;
        String localDeviceId;
        long maxSeenCounter;
        try {
            room = dao.findRoom(roomId);
            strokeEntities = dao.strokes(roomId);
            readPendingUpdates(roomId, outbox);
            draftEntities = dao.failedDrafts(roomId);
            tombstones = tombstoneIds(roomId);
            DeviceMetaEntity meta = dao.anyDeviceMeta();
            localDeviceId = meta == null ? null : meta.deviceId;
            maxSeenCounter = meta == null ? 0L : meta.maxSeenCounter;
        } catch (RuntimeException e) {
            lastErrorMessage = "读取本地库失败：" + e.getMessage();
            return;
        }

        List<FailedDraft> failedDrafts = new ArrayList<>(draftEntities.size());
        for (FailedDraftEntity entity : draftEntities) {
            try {
                failedDrafts.add(entity.toFailedDraft());
            } catch (RuntimeException e) {
                lastErrorMessage = "失败草稿损坏：" + entity.opId;
            }
        }

        Set<String> hidden = new HashSet<>(tombstones);
        for (BoardUpdate update : outbox) {
            if (update.type() == OpType.ERASE) {
                hidden.addAll(update.erasedStrokeIds());
            }
        }
        List<Stroke> visible = new ArrayList<>();
        Set<String> confirmedIds = new HashSet<>();
        for (StrokeEntity entity : strokeEntities) {
            confirmedIds.add(entity.strokeId);
            if (!hidden.contains(entity.strokeId)) {
                visible.add(entity.toStroke());
            }
        }
        for (BoardUpdate update : outbox) {
            if (update.type() == OpType.ADD
                    && !confirmedIds.contains(update.stroke().strokeId())
                    && !hidden.contains(update.stroke().strokeId())) {
                visible.add(update.stroke());
            }
        }
        visible.sort(Stroke.drawingOrder());

        boolean initialized = room != null && room.initialized;
        long revision = revisions.computeIfAbsent(roomId, id -> new AtomicLong()).incrementAndGet();

        MutableLiveData<BoardSnapshot> boardData = boards.get(roomId);
        if (boardData != null) {
            boardData.postValue(new BoardSnapshot(roomId, revision, initialized, visible, localDeviceId));
        }
        MutableLiveData<RoomUiState> roomData = roomStates.get(roomId);
        if (roomData != null) {
            roomData.postValue(new RoomUiState(
                    roomId,
                    connectionState,
                    initialized,
                    outbox.size(),
                    failedDrafts.size(),
                    maxSeenCounter,
                    revision,
                    lastErrorMessage));
        }
        MutableLiveData<List<BoardUpdate>> outboxData = outboxes.get(roomId);
        if (outboxData != null) {
            outboxData.postValue(outbox);
        }
        MutableLiveData<List<FailedDraft>> draftData = drafts.get(roomId);
        if (draftData != null) {
            draftData.postValue(failedDrafts);
        }
    }

    private RoomUiState emptyUiState(String roomId) {
        return new RoomUiState(roomId, connectionState, false, 0, 0, 0L, 0L, lastErrorMessage);
    }

    private void dispatch(SubmitCallback callback, SubmitResult result) {
        if (callback == null) {
            return;
        }
        callbackExecutor.execute(() -> callback.onSubmitted(result));
    }
}
