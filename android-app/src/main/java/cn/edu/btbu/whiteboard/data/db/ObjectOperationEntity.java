package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.ForeignKey;

@Entity(tableName = "object_operation", indices = @Index({"board_id", "device_id", "counter"}), primaryKeys = {"board_id", "counter", "device_id"},
        foreignKeys = @ForeignKey(entity = FreeBoardEntity.class, parentColumns = "board_id",
                childColumns = "board_id", onDelete = ForeignKey.CASCADE))
public final class ObjectOperationEntity {
    @NonNull @ColumnInfo(name = "board_id") public final String boardId;
    public final long counter;
    @NonNull @ColumnInfo(name = "device_id") public final String deviceId;
    @NonNull public final String payload;

    public ObjectOperationEntity(@NonNull String boardId, long counter, @NonNull String deviceId,
                                 @NonNull String payload) {
        this.boardId = boardId;
        this.counter = counter;
        this.deviceId = deviceId;
        this.payload = payload;
    }
}
