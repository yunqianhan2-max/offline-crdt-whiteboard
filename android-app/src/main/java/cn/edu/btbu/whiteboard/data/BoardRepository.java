package cn.edu.btbu.whiteboard.data;

import androidx.lifecycle.LiveData;

import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.AckResult;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.FailedDraft;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RejectResult;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import java.util.Collection;
import java.util.List;

/** 提交本机操作、合并远端状态并提供画布与待发队列的可观察快照。 */
public interface BoardRepository {

    /**
     * 本安装实例的随机 UUID，写进 {@code device_meta}。
     *
     * <p>JOIN 需要它；两台验收机必须不同（T14 会查）。<b>不要在 UI 层另生成一份。</b></p>
     */
    String deviceId();

    // ---------------------------------------------------------------- 观察

    /**
     * 观察房间状态：连接态、待发条数、失败草稿数、是否已初始化。
     *
     * <p>返回的 {@link LiveData} 生命周期内共享同一个实例，初始值立即可用（不会先给 null）。
     * 画布内容不在这里，见 {@link #observeBoard(String)}。</p>
     */
    LiveData<RoomUiState> observeRoom(String roomId);

    /**
     * 观察可绘制白板：已确认可见笔迹 + 待发 ADD 叠加，已剔除墓碑与待发 ERASE，已排好绘制顺序。
     *
     * <p>{@link BoardSnapshot#revision()} 单调递增，值不变就不必重绘。</p>
     */
    LiveData<BoardSnapshot> observeBoard(String roomId);

    /**
     * 观察待发操作（Outbox），同步层按 counter 升序补发用的就是它。
     *
     * <p>也供调试面板展示“待上传 N 条”和 opId / payloadHash 前 8 位。</p>
     */
    LiveData<List<BoardUpdate>> observeOutbox(String roomId);

    /** 观察失败草稿（单独入口预览，不混入共享画布）。 */
    LiveData<List<FailedDraft>> observeFailedDrafts(String roomId);

    // ------------------------------------------------------------ 房间生命周期

    /**
     * 绑定当前操作的房间（切房必须重新调用）。
     *
     * <p>只做绑定，不建立网络连接——连接由同步层负责，状态通过
     * {@link #reportConnectionState(ConnectionState)} 回灌。</p>
     */
    void openRoom(String roomId);

    /** 解绑当前房间；之后的 submit 一律返回 {@code ROOM_NOT_OPEN}。 */
    void closeRoom();

    default void closeRoom(String roomId) {
        closeRoom();
    }

    // ------------------------------------------------------------ 提交本地动作

    /**
     * 提交一笔笔迹：同一事务内“分配 counter → 生成 opId/strokeId → 写 Outbox”。
     *
     * <p>成功回调 {@link SubmitResult.Status#SAVED_LOCALLY} 时，数据已经持久化，
     * 强停重开可恢复（T05），但<b>尚未上传</b>。</p>
     *
     * @param callback 可为 null（不需要结果时）
     */
    void submitStroke(String roomId, PendingStroke stroke, SubmitCallback callback);

    /**
     * 提交一次擦除。
     *
     * <p>方案 p8：一次 ERASE 最多 100 个编号，超出部分由实现<b>拆成多条独立操作</b>，
     * 每条有自己的 opId 与 counter，因此 {@link SubmitResult#opIds()} 可能多于一条。
     * 不许静默截断。</p>
     *
     * @param callback 可为 null
     */
    void submitErase(String roomId, Collection<String> strokeIds, SubmitCallback callback);

    // ------------------------------------------------------------ 合并远端状态

    /**
     * 合并一条远端 UPDATE（或本地待发回放）。
     *
     * <p>CRDT 合并是并集运算，天然幂等、可乱序：同 opId 到达多次返回
     * {@link ApplyResult#DUPLICATE}，不算错误。落库失败返回
     * {@link ApplyResult#STORAGE_FAILED}，<b>同步层必须据此停会话重拉快照</b>（T12）。</p>
     *
     * <p>调用线程不限（同步层在自己的线程调），实现内部串行化。</p>
     */
    ApplyResult mergeRemoteUpdate(BoardUpdate update);

    /**
     * 应用一份 SNAPSHOT：整体替换该房间的已确认笔迹、墓碑与 maxSeenCounter。
     *
     * <p>Outbox 不动（后续按 counter 补发）。<b>只有本方法返回 {@link ApplyResult#APPLIED}
     * 之后，房间才算 initialized</b>，中途失败绝不许宣称“加入完成”。</p>
     */
    ApplyResult applySnapshot(RoomSnapshot snapshot);

    // ------------------------------------------------------------ 处理确认

    /**
     * 处理 ACK：按冻结协议只核对 roomId + opId（ACK 不带 payloadHash），匹配后同一事务内
     * “合入已确认 + 删除 Outbox”。
     *
     * <p>重复 ACK 返回 {@link AckResult#DUPLICATE}。</p>
     */
    AckResult handleAck(AckMessage ack);

    /**
     * 处理 REJECT：把操作移出 Outbox、原样移入失败草稿。
     *
     * <p>不改原操作内容、不阻塞后续操作，也不回滚已确认状态
     * （墓碑是别人的笔迹，删不得）。</p>
     */
    RejectResult handleReject(RejectMessage reject);

    /** 清空某房间的失败草稿（用户在草稿入口点“全部删除”时用）。 */
    void clearFailedDrafts(String roomId);

    // ------------------------------------------------------------ 同步层回灌

    /**
     * 同步层上报连接态（唯一来源）。
     *
     * <p>UI 只读，不许自己推断；切房 / 重连时旧 epoch 的状态不应再写进来。</p>
     */
    void reportConnectionState(ConnectionState state);

    default void reportConnectionState(String roomId, ConnectionState state) {
        reportConnectionState(state);
    }

    // ------------------------------------------------------------ 回调

    /** 提交结果回调，<b>保证在主线程</b>执行。 */
    interface SubmitCallback {

        void onSubmitted(SubmitResult result);
    }
}
