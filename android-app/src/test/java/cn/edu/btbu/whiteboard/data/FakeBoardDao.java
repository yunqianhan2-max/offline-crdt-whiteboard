package cn.edu.btbu.whiteboard.data;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.edu.btbu.whiteboard.data.db.BoardDao;
import cn.edu.btbu.whiteboard.data.db.DeviceMetaEntity;
import cn.edu.btbu.whiteboard.data.db.FailedDraftEntity;
import cn.edu.btbu.whiteboard.data.db.OutboxEntity;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeTombstoneEntity;

/**
 * 纯内存 DAO 替身：让 {@link RoomBoardRepository} 的逻辑能在 JVM 上直接跑。
 *
 * <p>只为测试存在，不参与交付链路。语义刻意与 SQL 对齐：
 * 主键冲突覆盖、tombstone 用 IGNORE、清待发按 (roomId, opId)。</p>
 */
public final class FakeBoardDao implements BoardDao {

    private final Map<String, RoomEntity> rooms = new LinkedHashMap<>();
    private final Map<String, StrokeEntity> strokes = new LinkedHashMap<>();
    private final Map<String, StrokeTombstoneEntity> tombstones = new LinkedHashMap<>();
    private final Map<String, OutboxEntity> outbox = new LinkedHashMap<>();
    private final Map<String, FailedDraftEntity> drafts = new LinkedHashMap<>();
    private DeviceMetaEntity meta;

    /** 注入失败用：为 true 时下一次写操作抛异常，测试事务回滚。 */
    public boolean failNextWrite;

    private static String key(String a, String b) {
        return a + "\u0000" + b;
    }

    private void maybeFail() {
        if (failNextWrite) {
            failNextWrite = false;
            throw new IllegalStateException("注入的写失败");
        }
    }

    // ------------------------------------------------------------------ room

    @Override
    public void upsertRoom(RoomEntity room) {
        maybeFail();
        rooms.put(room.roomId, copy(room));
    }

    @Override
    public RoomEntity findRoom(String roomId) {
        RoomEntity room = rooms.get(roomId);
        return room == null ? null : copy(room);
    }

    @Override
    public LiveData<RoomEntity> observeRoom(String roomId) {
        return new MutableLiveData<>(findRoom(roomId));
    }

    @Override
    public LiveData<List<RoomEntity>> observeOfflineOpenableRooms() {
        List<RoomEntity> openable = new ArrayList<>();
        for (RoomEntity room : rooms.values()) {
            if (room.initialized) {
                openable.add(copy(room));
            }
        }
        return new MutableLiveData<>(openable);
    }

    @Override
    public LiveData<List<RoomEntity>> observeKnownRooms() {
        List<RoomEntity> known = new ArrayList<>();
        for (RoomEntity room : rooms.values()) {
            if (room.roomCode != null) known.add(copy(room));
        }
        known.sort(java.util.Comparator.comparingLong((RoomEntity room) -> room.lastOpenedAt).reversed());
        return new MutableLiveData<>(known);
    }

    @Override
    public void setRoomInitialized(String roomId, boolean initialized) {
        maybeFail();
        RoomEntity room = rooms.get(roomId);
        if (room != null) {
            room.initialized = initialized;
        }
    }

    @Override
    public void touchRoom(String roomId, long openedAt) {
        RoomEntity room = rooms.get(roomId);
        if (room != null) {
            room.lastOpenedAt = openedAt;
        }
    }

    @Override
    public int roomCount() {
        return rooms.size();
    }

    // ---------------------------------------------------------------- stroke

    @Override
    public void upsertStroke(StrokeEntity stroke) {
        maybeFail();
        strokes.put(key(stroke.roomId, stroke.strokeId), copy(stroke));
    }

    @Override
    public void upsertStrokes(List<StrokeEntity> entities) {
        for (StrokeEntity entity : entities) {
            upsertStroke(entity);
        }
    }

    @Override
    public List<StrokeEntity> strokes(String roomId) {
        List<StrokeEntity> result = new ArrayList<>();
        for (StrokeEntity entity : strokes.values()) {
            if (entity.roomId.equals(roomId)) {
                result.add(copy(entity));
            }
        }
        return result;
    }

    @Override
    public LiveData<List<StrokeEntity>> observeStrokes(String roomId) {
        return new MutableLiveData<>(strokes(roomId));
    }

    @Override
    public int strokeCount(String roomId) {
        return strokes(roomId).size();
    }

    @Override
    public StrokeEntity findStroke(String roomId, String strokeId) {
        StrokeEntity entity = strokes.get(key(roomId, strokeId));
        return entity == null ? null : copy(entity);
    }

    @Override
    public void deleteStrokes(String roomId) {
        strokes.keySet().removeIf(k -> k.startsWith(roomId + "\u0000"));
    }

    // ------------------------------------------------------------- tombstone

    @Override
    public void insertTombstone(StrokeTombstoneEntity tombstone) {
        maybeFail();
        tombstones.putIfAbsent(key(tombstone.roomId, tombstone.strokeId), copy(tombstone));
    }

    @Override
    public void insertTombstones(List<StrokeTombstoneEntity> entities) {
        for (StrokeTombstoneEntity entity : entities) {
            insertTombstone(entity);
        }
    }

    @Override
    public List<StrokeTombstoneEntity> tombstones(String roomId) {
        List<StrokeTombstoneEntity> result = new ArrayList<>();
        for (StrokeTombstoneEntity entity : tombstones.values()) {
            if (entity.roomId.equals(roomId)) {
                result.add(copy(entity));
            }
        }
        return result;
    }

    @Override
    public LiveData<List<StrokeTombstoneEntity>> observeTombstones(String roomId) {
        return new MutableLiveData<>(tombstones(roomId));
    }

    @Override
    public int tombstoneCount(String roomId) {
        return tombstones(roomId).size();
    }

    @Override
    public List<String> findTombstoneIds(String roomId, List<String> strokeIds) {
        List<String> found = new ArrayList<>();
        for (String id : strokeIds) if (findTombstone(roomId, id) != null) found.add(id);
        return found;
    }

    @Override
    public void saveAckReceipt(cn.edu.btbu.whiteboard.data.db.AckReceiptEntity receipt) {
        acknowledged.computeIfAbsent(receipt.roomId, id -> new java.util.HashSet<>()).add(receipt.opId);
    }

    private final java.util.Map<String, java.util.Set<String>> acknowledged = new java.util.HashMap<>();

    @Override
    public boolean isConfirmed(String roomId, String opId) {
        if (acknowledged.getOrDefault(roomId, java.util.Collections.emptySet()).contains(opId)) return true;
        for (StrokeEntity stroke : strokes(roomId)) {
            if ((stroke.deviceId + ":" + stroke.counter).equals(opId)) return true;
        }
        for (StrokeTombstoneEntity tombstone : tombstones(roomId)) {
            if (opId.equals(tombstone.erasedByOpId)) return true;
        }
        return false;
    }

    @Override
    public StrokeTombstoneEntity findTombstone(String roomId, String strokeId) {
        StrokeTombstoneEntity entity = tombstones.get(key(roomId, strokeId));
        return entity == null ? null : copy(entity);
    }

    @Override
    public void deleteTombstones(String roomId) {
        tombstones.keySet().removeIf(k -> k.startsWith(roomId + "\u0000"));
    }

    // ---------------------------------------------------------------- outbox

    @Override
    public void upsertOutbox(OutboxEntity entry) {
        maybeFail();
        outbox.put(key(entry.roomId, entry.opId), copy(entry));
    }

    @Override
    public List<OutboxEntity> outbox(String roomId) {
        List<OutboxEntity> result = new ArrayList<>();
        for (OutboxEntity entity : outbox.values()) {
            if (entity.roomId.equals(roomId)) {
                result.add(copy(entity));
            }
        }
        result.sort((a, b) -> Long.compare(a.counter, b.counter));
        return result;
    }

    @Override
    public LiveData<List<OutboxEntity>> observeOutbox(String roomId) {
        return new MutableLiveData<>(outbox(roomId));
    }

    @Override
    public OutboxEntity earliestOutbox(String roomId) {
        List<OutboxEntity> all = outbox(roomId);
        return all.isEmpty() ? null : all.get(0);
    }

    @Override
    public OutboxEntity findOutbox(String roomId, String opId) {
        OutboxEntity entity = outbox.get(key(roomId, opId));
        return entity == null ? null : copy(entity);
    }

    @Override
    public int outboxCount(String roomId) {
        return outbox(roomId).size();
    }

    @Override
    public void deleteOutbox(String roomId, String opId) {
        maybeFail();
        outbox.remove(key(roomId, opId));
    }

    @Override
    public void updateRetry(String roomId, String opId, int retryCount, long nextRetryAt) {
        OutboxEntity entity = outbox.get(key(roomId, opId));
        if (entity != null) {
            entity.retryCount = retryCount;
            entity.nextRetryAt = nextRetryAt;
        }
    }

    // ----------------------------------------------------------- device_meta

    @Override
    public void upsertDeviceMeta(DeviceMetaEntity meta) {
        maybeFail();
        this.meta = copy(meta);
    }

    @Override
    public DeviceMetaEntity findDeviceMeta(String deviceId) {
        return meta == null || !meta.deviceId.equals(deviceId) ? null : copy(meta);
    }

    @Override
    public int deviceMetaCount() {
        return meta == null ? 0 : 1;
    }

    @Override
    public DeviceMetaEntity anyDeviceMeta() {
        return meta == null ? null : copy(meta);
    }

    @Override
    public void updateMaxSeenCounter(String deviceId, long counter) {
        maybeFail();
        if (meta != null && meta.deviceId.equals(deviceId)) {
            meta.maxSeenCounter = counter;
        }
    }

    // ---------------------------------------------------------- failed_draft

    @Override
    public void upsertFailedDraft(FailedDraftEntity draft) {
        maybeFail();
        drafts.put(key(draft.roomId, draft.opId), copy(draft));
    }

    @Override
    public List<FailedDraftEntity> failedDrafts(String roomId) {
        List<FailedDraftEntity> result = new ArrayList<>();
        for (FailedDraftEntity entity : drafts.values()) {
            if (entity.roomId.equals(roomId)) {
                result.add(copy(entity));
            }
        }
        return result;
    }

    @Override
    public LiveData<List<FailedDraftEntity>> observeFailedDrafts(String roomId) {
        return new MutableLiveData<>(failedDrafts(roomId));
    }

    @Override
    public int failedDraftCount(String roomId) {
        return failedDrafts(roomId).size();
    }

    @Override
    public FailedDraftEntity findFailedDraft(String roomId, String opId) {
        FailedDraftEntity entity = drafts.get(key(roomId, opId));
        return entity == null ? null : copy(entity);
    }

    @Override
    public void deleteFailedDraft(String roomId, String opId) {
        drafts.remove(key(roomId, opId));
    }

    @Override
    public void clearFailedDrafts(String roomId) {
        drafts.keySet().removeIf(k -> k.startsWith(roomId + "\u0000"));
    }

    // ---------------------------------------------------------------- 复制

    private static RoomEntity copy(RoomEntity source) {
        return new RoomEntity(source.roomId, source.roomCode, source.initialized, source.lastOpenedAt);
    }

    private static StrokeEntity copy(StrokeEntity source) {
        StrokeEntity target = new StrokeEntity();
        target.roomId = source.roomId;
        target.strokeId = source.strokeId;
        target.deviceId = source.deviceId;
        target.counter = source.counter;
        target.color = source.color;
        target.width = source.width;
        target.pointsJson = source.pointsJson;
        target.createdAt = source.createdAt;
        return target;
    }

    private static StrokeTombstoneEntity copy(StrokeTombstoneEntity source) {
        return new StrokeTombstoneEntity(source.roomId, source.strokeId, source.erasedByOpId, source.erasedAt);
    }

    private static OutboxEntity copy(OutboxEntity source) {
        OutboxEntity target = new OutboxEntity();
        target.roomId = source.roomId;
        target.opId = source.opId;
        target.counter = source.counter;
        target.type = source.type;
        target.payloadJson = source.payloadJson;
        target.payloadHash = source.payloadHash;
        target.retryCount = source.retryCount;
        target.nextRetryAt = source.nextRetryAt;
        target.createdAt = source.createdAt;
        return target;
    }

    private static FailedDraftEntity copy(FailedDraftEntity source) {
        FailedDraftEntity target = new FailedDraftEntity();
        target.roomId = source.roomId;
        target.opId = source.opId;
        target.counter = source.counter;
        target.type = source.type;
        target.payloadJson = source.payloadJson;
        target.errorCode = source.errorCode;
        target.reason = source.reason;
        target.failedAt = source.failedAt;
        return target;
    }

    private static DeviceMetaEntity copy(DeviceMetaEntity source) {
        return new DeviceMetaEntity(source.deviceId, source.maxSeenCounter, source.installedAt);
    }
}
