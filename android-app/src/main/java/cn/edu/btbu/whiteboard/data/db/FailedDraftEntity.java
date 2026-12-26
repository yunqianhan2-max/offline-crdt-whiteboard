package cn.edu.btbu.whiteboard.data.db;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;

import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.FailedDraft;
import cn.edu.btbu.whiteboard.data.model.OpType;

/**
 * 失败草稿表（方案 p3、p7 的 {@code failed_draft}）：被服务端永久拒绝的操作及原因。
 *
 * <p>计划表“五张表”里没单列这张，但方案 V2 与 {@code BoardRepository} 的
 * {@code observeFailedDrafts} 都需要它——草稿必须能<b>强停重开后仍在</b>，
 * 所以落库，不留在内存。它<b>不参与同步、不进共享画布、不进状态摘要</b>。</p>
 */
@Entity(tableName = FailedDraftEntity.TABLE, indices = @Index({"room_id", "failed_at"}), primaryKeys = {"room_id", "op_id"})
public class FailedDraftEntity {

    public static final String TABLE = "failed_draft";

    @NonNull
    @ColumnInfo(name = "room_id")
    public String roomId = "";

    @NonNull
    @ColumnInfo(name = "op_id")
    public String opId = "";

    @ColumnInfo(name = "counter")
    public long counter;

    @ColumnInfo(name = "type")
    public String type;

    @ColumnInfo(name = "payload_json")
    public String payloadJson;

    @ColumnInfo(name = "error_code")
    public String errorCode;

    @ColumnInfo(name = "reason")
    public String reason;

    @ColumnInfo(name = "failed_at")
    public long failedAt;

    public FailedDraftEntity() {
    }

    public static FailedDraftEntity from(BoardUpdate update, String code, String reason, long failedAt) {
        FailedDraftEntity entity = new FailedDraftEntity();
        entity.roomId = update.roomId();
        entity.opId = update.opId();
        entity.counter = update.counter();
        entity.type = update.type().wireName();
        entity.payloadJson = OutboxEntity.encodePayload(update);
        entity.reason = reason;
        entity.errorCode = code;
        entity.failedAt = failedAt;
        return entity;
    }

    public FailedDraft toFailedDraft() {
        OpType opType = OpType.valueOf(type);
        BoardUpdate update = OutboxEntity.decodePayload(roomId, opId, counter, type, payloadJson, null);
        return new FailedDraft(
                roomId,
                opId,
                counter,
                opType,
                update.stroke(),
                update.erasedStrokeIds(),
                errorCode,
                reason,
                failedAt);
    }

    @Override
    public String toString() {
        return "FailedDraftEntity{opId='" + opId + "', code='" + errorCode + "'}";
    }
}
