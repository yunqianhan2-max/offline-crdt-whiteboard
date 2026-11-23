package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * 张04 · room 表：房间 ID、房间码、是否已初始化、最近打开时间。
 *
 * <p>{@code initialized} 的含义（方案 p2、p6）：<b>首次 SNAPSHOT 成功落库后才置 true</b>，
 * 只有 true 的房间才允许离线打开。离线房间列表就是按这一列筛的。</p>
 */
@Entity(tableName = RoomEntity.TABLE)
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
