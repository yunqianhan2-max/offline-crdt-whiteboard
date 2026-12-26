package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;

/** Durable evidence that a pending local operation was confirmed. */
@Entity(tableName = "ack_receipt", primaryKeys = {"room_id", "op_id"})
public final class AckReceiptEntity {
    @NonNull @ColumnInfo(name = "room_id") public final String roomId;
    @NonNull @ColumnInfo(name = "op_id") public final String opId;

    public AckReceiptEntity(@NonNull String roomId, @NonNull String opId) {
        this.roomId = roomId;
        this.opId = opId;
    }
}
