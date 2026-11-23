package cn.edu.btbu.whiteboard.data.model;

/**
 * 合并一条远端 UPDATE 或一份 SNAPSHOT 的结果。同步层按它决定“继续 / 停会话重拉快照”。
 *
 * <p>注意：CRDT 的合并天然幂等、可乱序，所以这里<b>没有 OUT_OF_ORDER</b>——
 * 乱序不是错误，落到 {@link #APPLIED} 即可。</p>
 */
public enum ApplyResult {

    /** 已合入并落库。 */
    APPLIED,

    /** 同 opId 已经处理过（重发、快照与缓冲重叠），幂等跳过，不用报错。 */
    DUPLICATE,

    /** 载荷不合法（缺字段、坐标非法、类型与内容不匹配）。 */
    INVALID,

    /** 超出边界：单条 UPDATE > 64 KiB，或快照 > 16 MiB。 */
    TOO_LARGE,

    /** 超出房间容量（500 笔 / 500 墓碑），或一次 ERASE 超 100 个编号。 */
    CAPACITY_EXCEEDED,

    /**
     * 本机落库失败（磁盘满、数据库异常）。
     * <b>必须让同步层停会话重拉快照</b>，绝不能忽略后继续宣称同步完成（T12）。
     */
    STORAGE_FAILED
}
