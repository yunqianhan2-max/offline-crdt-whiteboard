package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;

import java.util.List;

import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/**
 * 张05 · stroke 表：已确认笔迹，每笔一行，复合主键 (roomId, strokeId)。
 *
 * <p>点列以 JSON 存在 {@code points_json}（方案要求“JSON 点列”），
 * 读回时通过 {@link PointsCodec} 还原成不可变 {@link Stroke}。
 * 这张表只存<b>服务端已接受</b>的笔迹；未确认的编辑在 outbox 表里。</p>
 */
@Entity(tableName = StrokeEntity.TABLE, primaryKeys = {"room_id", "stroke_id"})
public class StrokeEntity {

    public static final String TABLE = "stroke";

    @NonNull
    @ColumnInfo(name = "room_id")
    public String roomId = "";

    /** strokeId 是独立的随机 UUID，不等于 opId（协议见 docs/fixtures/add-stroke.json）。 */
    @NonNull
    @ColumnInfo(name = "stroke_id")
    public String strokeId = "";

    @ColumnInfo(name = "device_id")
    public String deviceId;

    /** 绘制层级计数：counter → deviceId → strokeId 升序，后画的在上层。 */
    @ColumnInfo(name = "counter")
    public long counter;

    @ColumnInfo(name = "color")
    public int color;

    @ColumnInfo(name = "width")
    public float width;

    @ColumnInfo(name = "points_json")
    public String pointsJson;

    @ColumnInfo(name = "created_at")
    public long createdAt;

    public StrokeEntity() {
    }

    public static StrokeEntity from(String roomId, Stroke stroke, long createdAt) {
        StrokeEntity entity = new StrokeEntity();
        entity.roomId = roomId;
        entity.strokeId = stroke.strokeId();
        entity.deviceId = stroke.deviceId();
        entity.counter = stroke.counter();
        entity.color = stroke.color();
        entity.width = stroke.width();
        entity.pointsJson = PointsCodec.encode(stroke.points());
        entity.createdAt = createdAt;
        return entity;
    }

    public Stroke toStroke() {
        List<StrokePoint> points = PointsCodec.decode(pointsJson);
        return new Stroke(strokeId, deviceId, counter, color, width, points);
    }

    @Override
    public String toString() {
        return "StrokeEntity{roomId='" + roomId + "', strokeId='" + strokeId
                + "', counter=" + counter + ", points=" + (pointsJson == null ? 0 : pointsJson.length()) + "B}";
    }
}
