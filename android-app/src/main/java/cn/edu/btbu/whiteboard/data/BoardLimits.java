package cn.edu.btbu.whiteboard.data;

import cn.edu.btbu.whiteboard.core.SyncMessageCodec;

/**
 * 容量与边界常量（方案 p8）。<b>必须写进代码，不要散落成魔法数字。</b>
 */
public final class BoardLimits {

    /** opId 分隔符：{@code opId = deviceId + ":" + counter}。 */
    public static final String OP_ID_SEPARATOR = ":";

    /** 一次 ERASE 最多携带的编号数。 */
    public static final int MAX_ERASE_IDS_PER_OP = SyncMessageCodec.MAX_ERASE_IDS;

    /** 单条 UPDATE 的 UTF-8 上限。 */
    public static final int MAX_UPDATE_BYTES = SyncMessageCodec.MAX_UPDATE_BYTES;

    /** 房间容量：笔迹数上限。 */
    public static final int MAX_ROOM_STROKES = SyncMessageCodec.MAX_STROKES;

    /** 房间容量：墓碑数上限（含已擦除历史，首版不清理、不复用编号）。 */
    public static final int MAX_ROOM_TOMBSTONES = SyncMessageCodec.MAX_TOMBSTONES;

    /** 快照大小上限，16 MiB。 */
    public static final int MAX_SNAPSHOT_BYTES = SyncMessageCodec.MAX_SNAPSHOT_BYTES;

    /** 恢复规模基线：双方各 20 条待发（T05 测试基线）。 */
    public static final int RESTORE_BASELINE_PENDING = 20;

    private BoardLimits() {
    }

    /** 按方案公式拼 opId。 */
    public static String opId(String deviceId, long counter) {
        return deviceId + OP_ID_SEPARATOR + counter;
    }

    /** 一批擦除编号按 100 个一组需要拆成几条独立操作。 */
    public static int eraseBatchCount(int idCount) {
        if (idCount <= 0) {
            return 0;
        }
        return (idCount + MAX_ERASE_IDS_PER_OP - 1) / MAX_ERASE_IDS_PER_OP;
    }
}
