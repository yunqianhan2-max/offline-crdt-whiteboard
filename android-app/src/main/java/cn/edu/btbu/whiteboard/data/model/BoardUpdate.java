package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * 一条不可变的操作（UPDATE 的载荷载体），本地待发与远端合并共用同一个类型。
 *
 * <p>为什么本地待发也用这个类：方案 §8 要求“模型单一来源”，
 * 本地 Outbox 里的东西必须和网上传的是同一份内容，否则重发时算出的 payloadHash 会变，
 * 服务端就认不出“这条我收过了”（opId 不变 = 同一条操作的又一次投递）。</p>
 *
 * <p>ERASE 的编号集合按字典序排序后固化，保证规范编码稳定。</p>
 */
public final class BoardUpdate {

    private final String roomId;
    private final String opId;
    private final long counter;
    private final OpType type;
    private final Stroke stroke;
    private final List<String> erasedStrokeIds;
    private final String payloadHash;

    private BoardUpdate(String roomId,
                        String opId,
                        long counter,
                        OpType type,
                        Stroke stroke,
                        List<String> erasedStrokeIds,
                        String payloadHash) {
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("roomId 不能为空");
        }
        if (opId == null || opId.isEmpty()) {
            throw new IllegalArgumentException("opId 不能为空");
        }
        if (counter <= 0L) {
            throw new IllegalArgumentException("counter 必须是正整数: " + counter);
        }
        this.roomId = roomId;
        this.opId = opId;
        this.counter = counter;
        this.type = Objects.requireNonNull(type, "type");
        this.stroke = stroke;
        this.erasedStrokeIds = erasedStrokeIds;
        this.payloadHash = payloadHash;
        if (type == OpType.ADD && stroke == null) {
            throw new IllegalArgumentException("ADD 操作必须带完整笔迹");
        }
        if (type == OpType.ERASE && (erasedStrokeIds == null || erasedStrokeIds.isEmpty())) {
            throw new IllegalArgumentException("ERASE 操作必须带至少一个笔迹编号");
        }
    }

    /** 新增一笔。{@code payloadHash} 允许为空（本地刚生成、尚未算摘要）。 */
    public static BoardUpdate add(String roomId, String opId, long counter, Stroke stroke, String payloadHash) {
        return new BoardUpdate(roomId, opId, counter, OpType.ADD, Objects.requireNonNull(stroke, "stroke"),
                Collections.emptyList(), payloadHash);
    }

    /** 擦除一组编号（集合排序固化）。{@code payloadHash} 允许为空。 */
    public static BoardUpdate erase(String roomId,
                                    String opId,
                                    long counter,
                                    Collection<String> erasedStrokeIds,
                                    String payloadHash) {
        if (erasedStrokeIds == null || erasedStrokeIds.isEmpty()) {
            throw new IllegalArgumentException("ERASE 操作必须带至少一个笔迹编号");
        }
        List<String> sorted = new ArrayList<>(new TreeSet<>(erasedStrokeIds));
        return new BoardUpdate(roomId, opId, counter, OpType.ERASE, null, sorted, payloadHash);
    }

    /** 补上摘要后的副本（仓库算出 payloadHash 之后用）。 */
    public BoardUpdate withPayloadHash(String newPayloadHash) {
        return new BoardUpdate(roomId, opId, counter, type, stroke, erasedStrokeIds, newPayloadHash);
    }

    public String roomId() {
        return roomId;
    }

    public String opId() {
        return opId;
    }

    public long counter() {
        return counter;
    }

    public OpType type() {
        return type;
    }

    /** 仅 ADD 非空。 */
    public Stroke stroke() {
        return stroke;
    }

    /** 仅 ERASE 非空；已按字典序排序且不可变。 */
    public List<String> erasedStrokeIds() {
        return erasedStrokeIds;
    }

    /** 规范载荷摘要（SHA-256 十六进制）；本地刚生成或未计算时为 {@code null}。 */
    public String payloadHash() {
        return payloadHash;
    }

    /** 便于 UI 调试面板展示被擦编号数量。 */
    public int erasedCount() {
        return erasedStrokeIds.size();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BoardUpdate)) {
            return false;
        }
        BoardUpdate that = (BoardUpdate) o;
        return counter == that.counter
                && roomId.equals(that.roomId)
                && opId.equals(that.opId)
                && type == that.type
                && Objects.equals(stroke, that.stroke)
                && erasedStrokeIds.equals(that.erasedStrokeIds);
    }

    @Override
    public int hashCode() {
        return Objects.hash(roomId, opId, counter, type, stroke, erasedStrokeIds);
    }

    @Override
    public String toString() {
        return "BoardUpdate{room='" + roomId + "', opId='" + opId + "', counter=" + counter
                + ", type=" + type + ", erased=" + erasedStrokeIds.size()
                + ", hash=" + (payloadHash == null ? "null" : payloadHash.substring(0, Math.min(8, payloadHash.length())))
                + '}';
    }
}
