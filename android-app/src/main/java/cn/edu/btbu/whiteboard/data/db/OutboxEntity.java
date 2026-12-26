package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.Stroke;

/**
 * outbox 表：已落库但还没收到 ACK 的操作，复合主键 (roomId, opId)。
 *
 * <p>存的是<b>原始载荷</b>：重开 App 后读出来的 opId、内容、payloadHash 必须与当初发送的
 * 完全一致，否则服务端去重失效（方案 p4）。{@code retryCount / nextRetryAt} 供退避重试用，
 * 重试<b>只改这两个字段，绝不改载荷</b>。</p>
 */
@Entity(tableName = OutboxEntity.TABLE, indices = @Index({"room_id", "counter"}), primaryKeys = {"room_id", "op_id"})
public class OutboxEntity {

    public static final String TABLE = "outbox";

    @NonNull
    @ColumnInfo(name = "room_id")
    public String roomId = "";

    @NonNull
    @ColumnInfo(name = "op_id")
    public String opId = "";

    @ColumnInfo(name = "counter")
    public long counter;

    /** {@link OpType#wireName()}。 */
    @ColumnInfo(name = "type")
    public String type;

    /** 原始载荷 JSON（ADD 存整笔，ERASE 存编号集合）。 */
    @ColumnInfo(name = "payload_json")
    public String payloadJson;

    /** 本地记录的载荷摘要。ACK v1 只按房间号和操作号匹配。 */
    @ColumnInfo(name = "payload_hash")
    public String payloadHash;

    @ColumnInfo(name = "retry_count")
    public int retryCount;

    @ColumnInfo(name = "next_retry_at")
    public long nextRetryAt;

    @ColumnInfo(name = "created_at")
    public long createdAt;

    public OutboxEntity() {
    }

    public static OutboxEntity from(BoardUpdate update, long createdAt) {
        OutboxEntity entity = new OutboxEntity();
        entity.roomId = update.roomId();
        entity.opId = update.opId();
        entity.counter = update.counter();
        entity.type = update.type().wireName();
        entity.payloadJson = encodePayload(update);
        entity.payloadHash = update.payloadHash();
        entity.retryCount = 0;
        entity.nextRetryAt = 0L;
        entity.createdAt = createdAt;
        return entity;
    }

    /** 还原成待发操作；载荷解析失败会抛 {@link IllegalStateException}（库已损坏，应上报而不是静默丢弃）。 */
    public BoardUpdate toBoardUpdate() {
        return decodePayload(roomId, opId, counter, type, payloadJson, payloadHash);
    }

    // ---------------------------------------------------------- 载荷编解码

    /** 把操作内容编码成稳定的 JSON 对象（字段顺序固定，便于人工比对）。 */
    public static String encodePayload(BoardUpdate update) {
        try {
            JSONObject json = new JSONObject();
            if (update.type() == OpType.ADD) {
                Stroke stroke = update.stroke();
                json.put("strokeId", stroke.strokeId());
                json.put("deviceId", stroke.deviceId());
                json.put("counter", stroke.counter());
                json.put("color", stroke.color());
                json.put("width", (double) stroke.width());
                json.put("points", new JSONArray(PointsCodec.encode(stroke.points())));
            } else {
                JSONArray erased = new JSONArray();
                for (String id : update.erasedStrokeIds()) {
                    erased.put(id);
                }
                json.put("erased", erased);
            }
            return json.toString();
        } catch (JSONException e) {
            throw new IllegalStateException("待发载荷编码失败: " + e.getMessage(), e);
        }
    }

    /** 从库里的载荷还原操作。 */
    public static BoardUpdate decodePayload(String roomId, String opId, long counter,
                                            String type, String payloadJson, String payloadHash) {
        try {
            JSONObject json = new JSONObject(payloadJson);
            OpType opType = OpType.valueOf(type);
            if (opType == OpType.ADD) {
                Stroke stroke = new Stroke(
                        json.getString("strokeId"),
                        json.getString("deviceId"),
                        json.getLong("counter"),
                        json.getInt("color"),
                        (float) json.getDouble("width"),
                        PointsCodec.decode(json.getJSONArray("points").toString()));
                return BoardUpdate.add(roomId, opId, counter, stroke, payloadHash);
            }
            JSONArray erased = json.getJSONArray("erased");
            java.util.List<String> ids = new java.util.ArrayList<>(erased.length());
            for (int i = 0; i < erased.length(); i++) {
                ids.add(erased.getString(i));
            }
            return BoardUpdate.erase(roomId, opId, counter, ids, payloadHash);
        } catch (JSONException e) {
            throw new IllegalStateException("待发载荷已损坏（opId=" + opId + "）: " + e.getMessage(), e);
        }
    }

    @Override
    public String toString() {
        return "OutboxEntity{opId='" + opId + "', counter=" + counter + ", type='" + type
                + "', retryCount=" + retryCount + '}';
    }
}
