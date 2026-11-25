package cn.edu.btbu.whiteboard.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import cn.edu.btbu.whiteboard.data.memory.InMemoryBoardRepository;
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
import cn.edu.btbu.whiteboard.data.model.StrokePoint;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link BoardRepository} 的契约测试：把接口承诺的行为钉死，任何人换实现都要过这套。
 *
 * <p>覆盖提交 / ACK / REJECT / 远端合并 / 擦除分批 / 容量与边界，对应 T03、T05、T11 的
 * 内部状态断言；不覆盖真实网络与持久化（那要靠 Room 实现的 instrumentation）。</p>
 */
public class BoardRepositoryContractTest {

    private static final String ROOM = "room-1";
    private static final String DEVICE = "device-a";

    private InMemoryBoardRepository repository;

    @Before
    public void setUp() {
        // LiveData 在纯 JVM 下需要主线程执行器，这里同步执行，等价于 InstantTaskExecutorRule。
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override
            public void executeOnDiskIO(Runnable runnable) {
                runnable.run();
            }

            @Override
            public void postToMainThread(Runnable runnable) {
                runnable.run();
            }

            @Override
            public boolean isMainThread() {
                return true;
            }
        });
        repository = InMemoryBoardRepository.forPreview(DEVICE);
    }

    @After
    public void tearDown() {
        repository.shutdown();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void submitStroke_persistsToOutboxAndIsDrawableImmediately() {
        openInitializedRoom();

        SubmitResult result = submitDetached(PendingStroke.dotOf(10f, 20f));

        assertEquals(SubmitResult.Status.SAVED_LOCALLY, result.status());
        assertEquals(1, result.opIds().size());
        assertEquals(1, result.counters().size());
        // opId = deviceId + ":" + counter
        assertEquals(BoardLimits.opId(DEVICE, result.counters().get(0)), result.opIds().get(0));

        RoomUiState state = repository.observeRoom(ROOM).getValue();
        assertNotNull(state);
        assertEquals(1, state.pendingCount());
        assertFalse("待发未确认，不算已同步", state.isFullySynced());

        BoardSnapshot board = repository.observeBoard(ROOM).getValue();
        assertNotNull(board);
        assertEquals("待发的 ADD 必须立即可画", 1, board.strokeCount());
        String strokeId = board.visibleStrokes().get(0).strokeId();
        assertNotEquals("strokeId 必须独立于 opId（协议要求每笔单独 UUID）",
                result.opIds().get(0), strokeId);
        assertTrue("strokeId 必须是校验通过的小写 UUID",
                strokeId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }

    @Test
    public void submitBeforeSnapshot_isRejectedBecauseRoomIsNotInitialized() {
        repository.openRoom(ROOM);

        SubmitResult result = submitDetached(PendingStroke.dotOf(1f, 1f));

        assertEquals(SubmitResult.Status.ROOM_NOT_INITIALIZED, result.status());
        assertEquals(0, repository.observeOutbox(ROOM).getValue().size());
    }

    @Test
    public void submitWithoutOpenRoom_isRejected() {
        SubmitResult result = submitDetached(PendingStroke.dotOf(1f, 1f));

        assertEquals(SubmitResult.Status.ROOM_NOT_OPEN, result.status());
    }

    @Test
    public void ack_movesOutboxToConfirmedAndIsIdempotent() {
        openInitializedRoom();
        SubmitResult submitted = submitDetached(PendingStroke.dotOf(5f, 5f));
        String opId = submitted.opIds().get(0);
        String hash = pendingHash(opId);

        AckResult first = repository.handleAck(new AckMessage(ROOM, opId, hash));
        AckResult second = repository.handleAck(new AckMessage(ROOM, opId, hash));

        assertEquals(AckResult.CONFIRMED, first);
        assertEquals("重复 ACK 必须幂等", AckResult.DUPLICATE, second);
        assertEquals(0, repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals(1, repository.observeBoard(ROOM).getValue().strokeCount());
        assertFalse("连接态还没就绪，不能算已同步",
                repository.observeRoom(ROOM).getValue().isFullySynced());
        repository.reportConnectionState(ConnectionState.READY);
        assertTrue("快照已落库 + READY + 待发 0 = 已同步",
                repository.observeRoom(ROOM).getValue().isFullySynced());
    }

    @Test
    public void ackWithoutPayloadHash_isAcceptedPerProtocol() {
        openInitializedRoom();
        SubmitResult submitted = submitDetached(PendingStroke.dotOf(1f, 2f));
        String opId = submitted.opIds().get(0);

        // 协议 ACK 只有 roomId + opId，不带 payloadHash（见 docs/protocol.md）
        AckResult result = repository.handleAck(new AckMessage(ROOM, opId));

        assertEquals(AckResult.CONFIRMED, result);
        assertEquals(0, repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals(1, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void ack_withMismatchedHash_doesNotConfirm() {
        openInitializedRoom();
        SubmitResult submitted = submitDetached(PendingStroke.dotOf(5f, 5f));
        String opId = submitted.opIds().get(0);

        AckResult result = repository.handleAck(new AckMessage(ROOM, opId, "deadbeef"));

        assertEquals(AckResult.HASH_MISMATCH, result);
        assertEquals("hash 不符时待发必须保留", 1, repository.observeRoom(ROOM).getValue().pendingCount());
    }

    @Test
    public void reject_movesToFailedDraftAndLeavesSharedBoard() {
        openInitializedRoom();
        SubmitResult submitted = submitDetached(PendingStroke.dotOf(7f, 7f));
        String opId = submitted.opIds().get(0);

        RejectResult rejected = repository.handleReject(
                RejectMessage.permanent(ROOM, opId, "INVALID_COORDINATE", "坐标越界"));

        assertEquals(RejectResult.DRAFTED, rejected);
        assertEquals(0, repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals(1, repository.observeRoom(ROOM).getValue().failedDraftCount());
        assertEquals("被拒操作不得进入共享画布", 0, repository.observeBoard(ROOM).getValue().strokeCount());

        List<FailedDraft> drafts = repository.observeFailedDrafts(ROOM).getValue();
        assertNotNull(drafts);
        assertEquals(1, drafts.size());
        assertEquals(opId, drafts.get(0).opId());
        assertEquals("INVALID_COORDINATE", drafts.get(0).code());
        assertNotNull("草稿要保留原始笔迹用于预览", drafts.get(0).stroke());
    }

    @Test
    public void erase_isBatchedByHundredAndHidesStrokes() {
        openInitializedRoom();
        // 先建 3 笔已确认笔迹
        List<String> strokeIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            SubmitResult submitted = submitDetached(PendingStroke.dotOf(i, i));
            String opId = submitted.opIds().get(0);
            // 擦除按 strokeId 定位，不能拿 opId（协议见 docs/fixtures/erase-strokes.json）
            String strokeId = strokeIdFor(opId);
            repository.handleAck(new AckMessage(ROOM, opId, pendingHash(opId)));
            strokeIds.add(strokeId);
        }
        assertEquals(3, repository.observeBoard(ROOM).getValue().strokeCount());

        List<String> eraseTargets = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            eraseTargets.add("ghost-" + i);
        }
        eraseTargets.addAll(strokeIds);

        SubmitResult result = submitEraseDetached(eraseTargets);

        assertEquals(SubmitResult.Status.SAVED_LOCALLY, result.status());
        assertEquals("153 个编号应拆成 2 条独立操作",
                BoardLimits.eraseBatchCount(153), result.opIds().size());
        assertEquals(2, result.opIds().size());
        assertEquals("待发 ERASE 必须立刻隐藏笔迹",
                0, repository.observeBoard(ROOM).getValue().strokeCount());
        assertEquals(2, repository.observeRoom(ROOM).getValue().pendingCount());
    }

    @Test
    public void remoteUpdate_isMergedAndDeduplicated() {
        openInitializedRoom();
        Stroke remote = new Stroke("00000000-0000-4000-8000-0000000000d9", "device-b", 9L, 0xFF00FF00, 6f,
                Arrays.asList(new StrokePoint(1f, 1f), new StrokePoint(2f, 2f)));
        BoardUpdate update = BoardUpdate.add(ROOM, remote.strokeId(), remote.counter(), remote, "hash-b");

        ApplyResult first = repository.mergeRemoteUpdate(update);
        ApplyResult second = repository.mergeRemoteUpdate(update);

        assertEquals(ApplyResult.APPLIED, first);
        assertEquals("同 opId 重复到达必须幂等", ApplyResult.DUPLICATE, second);
        assertEquals(1, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void snapshot_replacesConfirmedStateAndKeepsOutbox() {
        openInitializedRoom();
        SubmitResult pendingResult = submitDetached(PendingStroke.dotOf(3f, 3f));
        assertNotNull(pendingResult);

        Stroke remote = new Stroke("00000000-0000-4000-8000-0000000000d4", "device-b", 4L, 0xFF0000FF, 3f,
                Collections.singletonList(new StrokePoint(9f, 9f)));
        RoomSnapshot snapshot = new RoomSnapshot(ROOM, 1,
                Collections.singletonList(remote),
                Collections.singleton("00000000-0000-4000-8000-0000000000d1"),
                4L,
                1024L);

        ApplyResult applied = repository.applySnapshot(snapshot);

        assertEquals(ApplyResult.APPLIED, applied);
        assertEquals("快照不许清掉待发操作", 1, repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals("快照里的笔迹要能画", 2, repository.observeBoard(ROOM).getValue().strokeCount());
        assertTrue(repository.observeRoom(ROOM).getValue().initialized());
    }

    @Test
    public void oversizeSnapshot_isRejected() {
        openInitializedRoom();
        RoomSnapshot tooLarge = new RoomSnapshot(ROOM, 1, Collections.emptyList(),
                Collections.emptySet(), 0L, BoardLimits.MAX_SNAPSHOT_BYTES + 1L);

        assertEquals(ApplyResult.TOO_LARGE, repository.applySnapshot(tooLarge));
    }

    @Test
    public void connectionState_isReportedBySyncLayerOnly() {
        openInitializedRoom();

        repository.reportConnectionState(ConnectionState.SYNCING);
        assertEquals(ConnectionState.SYNCING, repository.observeRoom(ROOM).getValue().connectionState());
        assertFalse(repository.observeRoom(ROOM).getValue().isFullySynced());

        repository.reportConnectionState(ConnectionState.READY);
        assertEquals(ConnectionState.READY, repository.observeRoom(ROOM).getValue().connectionState());
        assertTrue("已落库 + READY + 无待发 = 已同步",
                repository.observeRoom(ROOM).getValue().isFullySynced());
    }

    @Test
    public void closeRoom_blocksFurtherSubmissions() {
        openInitializedRoom();
        repository.closeRoom();

        SubmitResult result = submitDetached(PendingStroke.dotOf(1f, 2f));

        assertEquals(SubmitResult.Status.ROOM_NOT_OPEN, result.status());
    }

    // ------------------------------------------------------------ helpers

    private void openInitializedRoom() {
        repository.openRoom(ROOM);
        RoomSnapshot emptySnapshot = new RoomSnapshot(ROOM, 1, Collections.emptyList(),
                Collections.emptySet(), 0L, 0L);
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(emptySnapshot));
    }

    private String pendingHash(String opId) {
        for (BoardUpdate update : repository.observeOutbox(ROOM).getValue()) {
            if (update.opId().equals(opId)) {
                return update.payloadHash();
            }
        }
        throw new AssertionError("找不到待发操作: " + opId);
    }

    /** 取某条待发操作对应的 strokeId（擦除要按 strokeId 定位，不是 opId）。 */
    private String strokeIdFor(String opId) {
        for (BoardUpdate update : repository.observeOutbox(ROOM).getValue()) {
            if (update.opId().equals(opId)) {
                return update.stroke().strokeId();
            }
        }
        throw new AssertionError("找不到待发操作: " + opId);
    }

    private SubmitResult submitDetached(PendingStroke stroke) {
        return awaitSubmit(callback -> repository.submitStroke(ROOM, stroke, callback));
    }

    private SubmitResult submitEraseDetached(List<String> strokeIds) {
        return awaitSubmit(callback -> repository.submitErase(ROOM, strokeIds, callback));
    }

    private SubmitResult awaitSubmit(SubmitInvoker invoker) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        invoker.invoke(result -> {
            holder.set(result);
            latch.countDown();
        });
        try {
            assertTrue("提交回调超时未返回", latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待提交回调被中断", e);
        }
        assertNotNull("提交未回调", holder.get());
        return holder.get();
    }

    private interface SubmitInvoker {
        void invoke(BoardRepository.SubmitCallback callback);
    }
}
