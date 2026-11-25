package cn.edu.btbu.whiteboard.data.model;

import java.util.Objects;

/**
 * 房间状态（给房间页和画布页顶部的状态条用）。
 *
 * <p>至少包含方案要求的四项：连接态、待发条数、失败草稿数、是否已初始化。
 * 画布内容不在这里——它由 {@code BoardRepository#observeBoard} 单独给，
 * 避免“连接态变一下就重绘全部笔迹”。</p>
 *
 * <p>示例文案：{@code 已保存到本机，当前离线，待上传 3 条}。</p>
 */
public final class RoomUiState {

    private final String roomId;
    private final ConnectionState connectionState;
    private final boolean initialized;
    private final int pendingCount;
    private final int failedDraftCount;
    private final long maxSeenCounter;
    private final long boardRevision;
    private final String lastErrorMessage;

    public RoomUiState(String roomId,
                       ConnectionState connectionState,
                       boolean initialized,
                       int pendingCount,
                       int failedDraftCount,
                       long maxSeenCounter,
                       long boardRevision,
                       String lastErrorMessage) {
        this.roomId = roomId;
        this.connectionState = Objects.requireNonNull(connectionState, "connectionState");
        this.initialized = initialized;
        this.pendingCount = Math.max(0, pendingCount);
        this.failedDraftCount = Math.max(0, failedDraftCount);
        this.maxSeenCounter = Math.max(0L, maxSeenCounter);
        this.boardRevision = Math.max(0L, boardRevision);
        this.lastErrorMessage = lastErrorMessage;
    }

    public String roomId() {
        return roomId;
    }

    public ConnectionState connectionState() {
        return connectionState;
    }

    /** 是否已成功落库过首份快照；false 的房间不允许离线打开。 */
    public boolean initialized() {
        return initialized;
    }

    /** 待发操作条数（Outbox 行数）。 */
    public int pendingCount() {
        return pendingCount;
    }

    /** 失败草稿条数。 */
    public int failedDraftCount() {
        return failedDraftCount;
    }

    public long maxSeenCounter() {
        return maxSeenCounter;
    }

    /** 与 {@link BoardSnapshot#revision()} 对应。 */
    public long boardRevision() {
        return boardRevision;
    }

    /** 最近一次会话级错误（可空），只用于提示，不用于判断连接态。 */
    public String lastErrorMessage() {
        return lastErrorMessage;
    }

    /**
     * 是否真正“已同步”：SNAPSHOT 已落库、连接就绪、待发为 0。
     * 只看 {@code connectionState == READY} 是不够的（可能还在补发）。
     */
    public boolean isFullySynced() {
        return initialized && connectionState == ConnectionState.READY && pendingCount == 0;
    }
}
