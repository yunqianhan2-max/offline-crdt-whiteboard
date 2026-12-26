package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

@Entity(tableName = RoomEntity.TABLE, indices = @Index({"initialized", "last_opened_at"}))
public class RoomEntity {

    public static final String TABLE = "room";

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "room_id")
    public String roomId = "";

    @ColumnInfo(name = "room_code")
    public String roomCode;

    @ColumnInfo(name = "initialized")
    public boolean initialized;

    @ColumnInfo(name = "last_opened_at")
    public long lastOpenedAt;

    public RoomEntity() {
    }

    @Ignore
    public RoomEntity(@NonNull String roomId, String roomCode, boolean initialized, long lastOpenedAt) {
        this.roomId = roomId;
        this.roomCode = roomCode;
        this.initialized = initialized;
        this.lastOpenedAt = lastOpenedAt;
    }

    /** 只允许已初始化的房间离线打开。 */
    public boolean isOpenableOffline() {
        return initialized;
    }

    @Override
    public String toString() {
        return "RoomEntity{roomId='" + roomId + "', roomCode='" + roomCode
                + "', initialized=" + initialized + ", lastOpenedAt=" + lastOpenedAt + '}';
    }
}
