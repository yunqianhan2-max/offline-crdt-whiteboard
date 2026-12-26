package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Ignore;

/**
 * stroke_tombstone 表：已确认的擦除记号，复合主键 (roomId, strokeId)。
 *
 * <p>擦除只加标记、不删原笔迹（2P-Set 思路），因此<b>标记可以先于笔迹到达</b>：
 * 先存 tombstone、后存旧 stroke，重读时旧笔依然隐藏。首版不清理、不复用编号。</p>
 */
@Entity(tableName = StrokeTombstoneEntity.TABLE, primaryKeys = {"room_id", "stroke_id"})
public class StrokeTombstoneEntity {

    public static final String TABLE = "stroke_tombstone";

    @NonNull
    @ColumnInfo(name = "room_id")
    public String roomId = "";

    @NonNull
    @ColumnInfo(name = "stroke_id")
    public String strokeId = "";

    /** 发起擦除的操作号，用于排查“谁擦的”；可为空（历史数据）。 */
    @ColumnInfo(name = "erased_by_op_id")
    public String erasedByOpId;

    @ColumnInfo(name = "erased_at")
    public long erasedAt;

    public StrokeTombstoneEntity() {
    }

    @Ignore
    public StrokeTombstoneEntity(@NonNull String roomId, @NonNull String strokeId,
                                 String erasedByOpId, long erasedAt) {
        this.roomId = roomId;
        this.strokeId = strokeId;
        this.erasedByOpId = erasedByOpId;
        this.erasedAt = erasedAt;
    }

    @Override
    public String toString() {
        return "StrokeTombstoneEntity{roomId='" + roomId + "', strokeId='" + strokeId + "'}";
    }
}
