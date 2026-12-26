package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

/**
 * device_meta 表：单行保存本安装实例的设备号与“已见最大逻辑计数”。
 *
 * <p>为什么必须有它：opId = deviceId + ":" + counter，而 counter 必须<b>全局单调</b>且
 * 重启后不能回退，否则新操作会撞上旧 opId（方案 p4）。所以计数要落库，且在
 * “分配计数 + 写 outbox”的同一事务里更新。</p>
 *
 * <p>deviceId 是安装时生成的随机 UUID，两台验收机必须不同（T14 会查）。</p>
 */
@Entity(tableName = DeviceMetaEntity.TABLE)
public class DeviceMetaEntity {

    public static final String TABLE = "device_meta";

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "device_id")
    public String deviceId = "";

    @ColumnInfo(name = "max_seen_counter")
    public long maxSeenCounter;

    @ColumnInfo(name = "installed_at")
    public long installedAt;

    public DeviceMetaEntity() {
    }

    @Ignore
    public DeviceMetaEntity(@NonNull String deviceId, long maxSeenCounter, long installedAt) {
        this.deviceId = deviceId;
        this.maxSeenCounter = maxSeenCounter;
        this.installedAt = installedAt;
    }

    @Override
    public String toString() {
        return "DeviceMetaEntity{deviceId='" + deviceId + "', maxSeenCounter=" + maxSeenCounter + '}';
    }
}
