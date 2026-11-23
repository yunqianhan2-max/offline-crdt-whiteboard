package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次本地提交的结果（异步回调的返回值）。
 *
 * <p>关键语义（方案 p5）：{@link Status#SAVED_LOCALLY} 只代表
 * <b>“已持久化到本机，强停重开可恢复”</b>，<b>不代表已上传</b>。
 * UI 必须等 ACK（待发条数减到 0）才能说“已上传服务器”。</p>
 *
 * <p>一次 {@code submitErase} 可能因为“一次 ≤ 100 个编号”被拆成多条独立操作，
 * 所以这里用列表返回全部 opId 与 counter。</p>
 */
public final class SubmitResult {

    /** 提交结果分类。 */
    public enum Status {
        /** 事务已提交：操作写进 Outbox，可安全对外说“已保存到本机”。 */
        SAVED_LOCALLY,
        /** 输入不合法（空点序列、笔宽非正、擦除编号为空或为 null）。 */
        INVALID_INPUT,
        /** 房间没打开（未调用 openRoom / 已 leaveRoom）。 */
        ROOM_NOT_OPEN,
        /** 房间还没拿到首份 SNAPSHOT，按方案不允许离线开写。 */
        ROOM_NOT_INITIALIZED,
        /** 超出容量：房间 500 笔 / 500 墓碑已满。 */
        CAPACITY_EXCEEDED,
        /** 超出单条 UPDATE 上限 64 KiB，需要拆分或提示，不能静默截断。 */
        TOO_LARGE,
        /** 本机落库失败（磁盘、数据库异常）。 */
        FAILED
    }

    private final Status status;
    private final List<String> opIds;
    private final List<Long> counters;
    private final String message;
    private final Throwable cause;

    private SubmitResult(Status status, List<String> opIds, List<Long> counters, String message, Throwable cause) {
        this.status = status;
        this.opIds = Collections.unmodifiableList(new ArrayList<>(opIds));
        this.counters = Collections.unmodifiableList(new ArrayList<>(counters));
        this.message = message;
        this.cause = cause;
    }

    public static SubmitResult savedLocally(List<String> opIds, List<Long> counters) {
        return new SubmitResult(Status.SAVED_LOCALLY, opIds, counters, null, null);
    }

    public static SubmitResult rejected(Status status, String message) {
        return new SubmitResult(status, Collections.emptyList(), Collections.emptyList(), message, null);
    }

    public static SubmitResult failed(String message, Throwable cause) {
        return new SubmitResult(Status.FAILED, Collections.emptyList(), Collections.emptyList(), message, cause);
    }

    public Status status() {
        return status;
    }

    /** 本次提交实际产生的 opId（ERASE 分批时可能多条）；非成功时为空列表。 */
    public List<String> opIds() {
        return opIds;
    }

    /** 与 {@link #opIds()} 一一对应的 counter。 */
    public List<Long> counters() {
        return counters;
    }

    /** 失败原因（可直接给用户看的中文短句）。 */
    public String message() {
        return message;
    }

    public Throwable cause() {
        return cause;
    }

    public boolean isSavedLocally() {
        return status == Status.SAVED_LOCALLY;
    }

    @Override
    public String toString() {
        return "SubmitResult{status=" + status + ", opIds=" + opIds + ", message=" + message + '}';
    }
}
