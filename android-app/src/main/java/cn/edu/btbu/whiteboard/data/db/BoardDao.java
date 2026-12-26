package cn.edu.btbu.whiteboard.data.db;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import java.util.List;

/** 画布数据库的单表操作和已确认快照替换事务。 */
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

    @Query("SELECT stroke_id FROM stroke_tombstone WHERE room_id = :roomId AND stroke_id IN (:strokeIds)")
    List<String> findTombstoneIds(String roomId, List<String> strokeIds);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void saveAckReceipt(AckReceiptEntity receipt);

    @Query("SELECT EXISTS(SELECT 1 FROM ack_receipt WHERE room_id = :roomId AND op_id = :opId UNION ALL "
            + "SELECT 1 FROM stroke WHERE room_id = :roomId "
            + "AND device_id || ':' || counter = :opId UNION ALL "
            + "SELECT 1 FROM stroke_tombstone WHERE room_id = :roomId AND erased_by_op_id = :opId)")
    boolean isConfirmed(String roomId, String opId);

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
