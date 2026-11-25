package cn.edu.btbu.whiteboard.data.model;

/**
 * 房间连接态，由同步层（{@code android-app/sync}）产生，data 层只负责透传给 UI。
 *
 * <p>UI 文案映射（方案 p5）：OFFLINE→“离线”、CONNECTING→“连接中”、
 * SYNCING→“同步中”、READY + 待发=0→“已同步”。<b>不要自己推断连接状态</b>。</p>
 */
public enum ConnectionState {

    /** 离线：没有可用连接；已初始化的房间仍可写，只进 Outbox。 */
    OFFLINE,

    /** 连接中：正在建 WebSocket / 发 JOIN，或断线后退避重连。 */
    CONNECTING,

    /** 同步中：JOIN 已发、SNAPSHOT 还没落库完成，此阶段不得对外宣称“已同步”。 */
    SYNCING,

    /** 就绪：SNAPSHOT 已落库；待发为 0 才是“已同步”，否则还在补发。 */
    READY,

    /** 出错：会话级故障已停会话（如缓冲溢出、落库失败），等待重连。 */
    ERROR
}
