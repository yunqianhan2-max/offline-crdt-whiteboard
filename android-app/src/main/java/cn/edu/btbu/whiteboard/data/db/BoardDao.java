package cn.edu.btbu.whiteboard.data.db;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import java.util.List;

/**
 * 张09 · BoardDao：五张业务表（room / stroke / stroke_tombstone / outbox / device_meta）
 * 加失败草稿表的读写入口。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>所有跨表写入必须由调用方放进 {@code runInTransaction}（见张12 的三个事务），
 *       这里只提供单表原子操作和一个 {@link #replaceConfirmed} 组合。</li>
 *   <li>观察类查询返回 {@link LiveData}，UI 直接订阅；写操作都在后台线程调用。</li>
 *   <li>清待发只按 (roomId, opId) 精准删除，<b>绝不</b>按房间整表删除，
 *       否则并发确认会把别人的待发也抹掉。</li>
 * </ul>
 */
@Dao
public interface BoardDao {

    // ------------------------------------------------------------------ room

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertRoom(RoomEntity room);

    @Query("SELECT * FROM room WHERE room_id = :roomId")
    RoomEntity findRoom(String roomId);

    @Query("SELECT * FROM room WHERE room_id = :roomId")
    LiveData<RoomEntity> observeRoom(String roomId);

    /** 离线房间列表：只有已初始化的房间才允许离线打开。 */
    @Query("SELECT * FROM room WHERE initialized = 1 ORDER BY last_opened_at DESC")
    LiveData<List<RoomEntity>> observeOfflineOpenableRooms();

    @Query("SELECT * FROM room WHERE room_code IS NOT NULL ORDER BY last_opened_at DESC")
    LiveData<List<RoomEntity>> observeKnownRooms();

    @Query("UPDATE room SET initialized = :initialized WHERE room_id = :roomId")
    void setRoomInitialized(String roomId, boolean initialized);

    @Query("UPDATE room SET last_opened_at = :openedAt WHERE room_id = :roomId")
    void touchRoom(String roomId, long openedAt);

    @Query("SELECT COUNT(*) FROM room")
    int roomCount();

    // ---------------------------------------------------------------- stroke

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertStroke(StrokeEntity stroke);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertStrokes(List<StrokeEntity> strokes);

    @Query("SELECT * FROM stroke WHERE room_id = :roomId")
    List<StrokeEntity> strokes(String roomId);

    @Query("SELECT * FROM stroke WHERE room_id = :roomId")
    LiveData<List<StrokeEntity>> observeStrokes(String roomId);

    @Query("SELECT COUNT(*) FROM stroke WHERE room_id = :roomId")
    int strokeCount(String roomId);

    @Query("SELECT * FROM stroke WHERE room_id = :roomId AND stroke_id = :strokeId")
    StrokeEntity findStroke(String roomId, String strokeId);

    @Query("DELETE FROM stroke WHERE room_id = :roomId")
    void deleteStrokes(String roomId);

    // ------------------------------------------------------------- tombstone

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertTombstone(StrokeTombstoneEntity tombstone);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertTombstones(List<StrokeTombstoneEntity> tombstones);

    @Query("SELECT * FROM stroke_tombstone WHERE room_id = :roomId")
    List<StrokeTombstoneEntity> tombstones(String roomId);

    @Query("SELECT * FROM stroke_tombstone WHERE room_id = :roomId")
    LiveData<List<StrokeTombstoneEntity>> observeTombstones(String roomId);

    @Query("SELECT COUNT(*) FROM stroke_tombstone WHERE room_id = :roomId")
    int tombstoneCount(String roomId);

    @Query("SELECT * FROM stroke_tombstone WHERE room_id = :roomId AND stroke_id = :strokeId")
    StrokeTombstoneEntity findTombstone(String roomId, String strokeId);

    @Query("DELETE FROM stroke_tombstone WHERE room_id = :roomId")
    void deleteTombstones(String roomId);

    // ---------------------------------------------------------------- outbox

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertOutbox(OutboxEntity entry);

    @Query("SELECT * FROM outbox WHERE room_id = :roomId ORDER BY counter ASC")
    List<OutboxEntity> outbox(String roomId);

    @Query("SELECT * FROM outbox WHERE room_id = :roomId ORDER BY counter ASC")
    LiveData<List<OutboxEntity>> observeOutbox(String roomId);

    @Query("SELECT * FROM outbox WHERE room_id = :roomId ORDER BY counter ASC LIMIT 1")
    OutboxEntity earliestOutbox(String roomId);

    @Query("SELECT * FROM outbox WHERE room_id = :roomId AND op_id = :opId")
    OutboxEntity findOutbox(String roomId, String opId);

    @Query("SELECT COUNT(*) FROM outbox WHERE room_id = :roomId")
    int outboxCount(String roomId);

    @Query("DELETE FROM outbox WHERE room_id = :roomId AND op_id = :opId")
    void deleteOutbox(String roomId, String opId);

    @Query("UPDATE outbox SET retry_count = :retryCount, next_retry_at = :nextRetryAt "
            + "WHERE room_id = :roomId AND op_id = :opId")
    void updateRetry(String roomId, String opId, int retryCount, long nextRetryAt);

    // ----------------------------------------------------------- device_meta

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertDeviceMeta(DeviceMetaEntity meta);

    @Query("SELECT * FROM device_meta WHERE device_id = :deviceId")
    DeviceMetaEntity findDeviceMeta(String deviceId);

    @Query("SELECT COUNT(*) FROM device_meta")
    int deviceMetaCount();

    /** 单行表，取唯一那行；首次启动时为 null，需要生成随机 deviceId 再插入。 */
    @Query("SELECT * FROM device_meta LIMIT 1")
    DeviceMetaEntity anyDeviceMeta();

    @Query("UPDATE device_meta SET max_seen_counter = :counter WHERE device_id = :deviceId")
    void updateMaxSeenCounter(String deviceId, long counter);

    // ---------------------------------------------------------- failed_draft

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertFailedDraft(FailedDraftEntity draft);

    @Query("SELECT * FROM failed_draft WHERE room_id = :roomId ORDER BY failed_at DESC")
    List<FailedDraftEntity> failedDrafts(String roomId);

    @Query("SELECT * FROM failed_draft WHERE room_id = :roomId ORDER BY failed_at DESC")
    LiveData<List<FailedDraftEntity>> observeFailedDrafts(String roomId);

    @Query("SELECT COUNT(*) FROM failed_draft WHERE room_id = :roomId")
    int failedDraftCount(String roomId);

    @Query("SELECT * FROM failed_draft WHERE room_id = :roomId AND op_id = :opId")
    FailedDraftEntity findFailedDraft(String roomId, String opId);

    @Query("DELETE FROM failed_draft WHERE room_id = :roomId AND op_id = :opId")
    void deleteFailedDraft(String roomId, String opId);

    @Query("DELETE FROM failed_draft WHERE room_id = :roomId")
    void clearFailedDrafts(String roomId);

    // ------------------------------------------------------------ 组合事务

    /**
     * 用一份快照整体替换某房间的已确认状态（笔迹 + 墓碑）。
     *
     * <p>{@code @Transaction} 保证“删旧 + 写新”要么全成要么全败：
     * 中途失败时旧数据仍在，房间不会被清成半截（T12 的前提）。
     * <b>Outbox 不动</b>，随后按 counter 补发。</p>
     */
    @Transaction
    default void replaceConfirmed(String roomId,
                                  List<StrokeEntity> newStrokes,
                                  List<StrokeTombstoneEntity> newTombstones) {
        deleteStrokes(roomId);
        deleteTombstones(roomId);
        if (newStrokes != null && !newStrokes.isEmpty()) {
            upsertStrokes(newStrokes);
        }
        if (newTombstones != null && !newTombstones.isEmpty()) {
            insertTombstones(newTombstones);
        }
    }
}
