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

/**
 * 数据层对外的唯一门面：UI 只认这个接口，同步层只往这里回灌。
 *
 * <h2>四组职责（对应分工表 张01）</h2>
 * <ol>
 *   <li><b>观察房间与白板</b>：{@link #observeRoom}、{@link #observeBoard}、
 *       {@link #observeOutbox}、{@link #observeFailedDrafts}，都是 {@link LiveData}，
 *       订阅后自动刷新，UI 不用手动刷新。</li>
 *   <li><b>提交本地动作</b>：{@link #submitStroke}、{@link #submitErase}，
 *       异步执行、结果走 {@link SubmitCallback}（回调在主线程）。</li>
 *   <li><b>合并远端状态</b>：{@link #mergeRemoteUpdate}、{@link #applySnapshot}，
 *       由同步层在收到 UPDATE / SNAPSHOT 时调用。</li>
 *   <li><b>处理确认</b>：{@link #handleAck}、{@link #handleReject}，
 *       由同步层在收到 ACK / REJECT 时调用。</li>
 * </ol>
 *
 * <h2>三条铁律（写实现时不许破）</h2>
 * <ul>
 *   <li><b>先落库再报“已保存”</b>：{@link SubmitCallback} 只在事务提交后才回调；
 *       触摸渲染绝不等网络。</li>
 *   <li><b>ACK 只清 Outbox 并合入已确认</b>：绝不重新生成 opId，重复 ACK 幂等返回。</li>
 *   <li><b>REJECT 不改原操作内容</b>：把原件原样搬进失败草稿，用户改完用新 opId 重新提交。</li>
 * </ul>
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>UI 不得直接调 DAO 或同步客户端；同步层不得直接改 UI 状态。</li>
 *   <li>模型类型全部来自 {@code data.model}（正式版与 {@code crdt-core} 对齐），
 *       不在这里另建同名字段不同的类。</li>
 *   <li>data 层不认识画布坐标系以外的任何 UI 概念（颜色是 ARGB int、坐标是 1000×1000 逻辑画布）。</li>
 * </ul>
 *
 * <h2>线程</h2>
 * 所有 {@code submit*} 方法<b>可以在主线程调用</b>，内部切后台执行；
 * {@link SubmitCallback} 保证在主线程回调。观察类方法返回的 {@link LiveData}
 * 可直接在主线程 {@code observe}。
 *
 * <p>当前可用实现：{@code cn.edu.btbu.whiteboard.data.memory.InMemoryBoardRepository}
 * （纯内存，供画布先联调）。正式实现将换成 Room 三表 + Outbox 事务。</p>
 */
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
     * <p>重复 ACK 返回 {@link AckResult#DUPLICATE}；hash 不一致返回
     * {@link AckResult#HASH_MISMATCH}（说明规范编码跑偏，必须告警，不许静默确认）。</p>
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

    // ------------------------------------------------------------ 回调

    /** 提交结果回调，<b>保证在主线程</b>执行。 */
    interface SubmitCallback {

        void onSubmitted(SubmitResult result);
    }
}
