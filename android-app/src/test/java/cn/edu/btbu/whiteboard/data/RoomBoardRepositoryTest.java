package cn.edu.btbu.whiteboard.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.data.db.OutboxEntity;
import cn.edu.btbu.whiteboard.data.memory.PreviewPayloadHasher;
import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.AckResult;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RejectResult;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 张12 的单元测试：用 {@link FakeBoardDao} 在 JVM 上验证 Room 实现的三条事务边界。
 *
 * <p>覆盖：占号与 opId 生成、ACK 幂等与房间/操作匹配、REJECT 进草稿、SNAPSHOT 置初始化并保留 Outbox、
 * ERASE 分批、远端增量去重、落库失败上报。</p>
 *
 * <p>说明：假 DAO 没有真正的事务回滚能力，回滚本身由 {@code RoomTransactionTest}（真 Room）验证；
 * 这里验证的是“失败时不会谎报成功、待发不会被误删”。</p>
 */
public class RoomBoardRepositoryTest {

    private static final String ROOM = "room-1";

    private FakeBoardDao dao;
    private RoomBoardRepository repository;

    @Before
    public void setUp() {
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
        dao = new FakeBoardDao();
        repository = new RoomBoardRepository(
                dao,
                Runnable::run,
                new PreviewPayloadHasher(),
                Runnable::run,
                directExecutor());
    }

    @After
    public void tearDown() {
        repository.shutdown();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void rejectsOversizedUpdatesWithoutWritingOutboxOrAdvancingCounter() {
        openInitializedRoom();
        var points = java.util.Collections.nCopies(8000, new cn.edu.btbu.whiteboard.data.model.StrokePoint(998, 999));
        SubmitResult result = submit(new PendingStroke(-1, 4f, points));
        assertEquals(SubmitResult.Status.TOO_LARGE, result.status());
        assertEquals(0, dao.outboxCount(ROOM));
        assertEquals(0, dao.anyDeviceMeta().maxSeenCounter);
    }

    @Test
    public void countsPendingEraseTargetsAgainstRoomCapacity() {
        openInitializedRoom();
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < BoardLimits.MAX_ROOM_TOMBSTONES; i++) {
            targets.add(new java.util.UUID(0, i).toString());
        }
        AtomicReference<SubmitResult> outcome = new AtomicReference<>();
        repository.submitErase(ROOM, targets, outcome::set);
        assertEquals(SubmitResult.Status.SAVED_LOCALLY, outcome.get().status());
        int queued = dao.outboxCount(ROOM);
        repository.submitErase(ROOM, java.util.Collections.singletonList(java.util.UUID.randomUUID().toString()),
                outcome::set);
        assertEquals(SubmitResult.Status.CAPACITY_EXCEEDED, outcome.get().status());
        assertEquals(queued, dao.outboxCount(ROOM));
    }

    @Test
    public void changesConnectionStateWithoutRepublishingBoard() {
        openInitializedRoom();
        var board = repository.observeBoard(ROOM);
        var status = repository.observeRoom(ROOM);
        var snapshot = board.getValue();
        repository.reportConnectionState(cn.edu.btbu.whiteboard.data.model.ConnectionState.READY);
        org.junit.Assert.assertSame(snapshot, board.getValue());
        assertEquals(cn.edu.btbu.whiteboard.data.model.ConnectionState.READY, status.getValue().connectionState());
        assertEquals(snapshot.revision(), status.getValue().boardRevision());
    }

    @Test
    public void distinguishesDuplicateUnknownAndWrongRoomAcks() {
        openInitializedRoom();
        SubmitResult saved = submit(PendingStroke.dotOf(12.6f, 24.4f));
        var confirmed = new AckMessage(ROOM, saved.opIds().get(0));
        assertEquals(AckResult.CONFIRMED, repository.handleAck(confirmed));
        assertEquals(AckResult.DUPLICATE, repository.handleAck(confirmed));
        assertEquals(AckResult.NOT_PENDING, repository.handleAck(new AckMessage(ROOM, repository.deviceId() + ":9")));
        assertEquals(AckResult.ROOM_MISMATCH, repository.handleAck(new AckMessage("missing", saved.opIds().get(0))));
        var point = repository.observeBoard(ROOM).getValue().visibleStrokes().get(0).points().get(0);
        assertEquals(13f, point.x(), 0f);
        assertEquals(24f, point.y(), 0f);
    }

    @Test
    public void submitStroke_allocatesOpIdFromDeviceMetaAndWritesOutbox() {
        openInitializedRoom();

        SubmitResult result = submit(PendingStroke.dotOf(10f, 20f));

        assertEquals(SubmitResult.Status.SAVED_LOCALLY, result.status());
        String opId = result.opIds().get(0);
        assertTrue("opId 必须是 deviceId:counter 形式", opId.contains(":"));
        var board = repository.observeBoard(ROOM).getValue();
        String strokeId = board.visibleStrokes().get(0).strokeId();
        assertEquals(strokeId, board.lastOwnStrokeId());
        assertNotEquals("strokeId 必须独立于 opId（协议要求每笔单独 UUID）", opId, strokeId);
        assertTrue("strokeId 必须是校验通过的小写 UUID",
                strokeId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        assertEquals(1, dao.outboxCount(ROOM));
        assertEquals("待发还没 ACK，不能进已确认表", 0, dao.strokeCount(ROOM));
        assertEquals(1, dao.anyDeviceMeta().maxSeenCounter);
        assertEquals("待发 ADD 必须立即可画",
                1, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void secondSubmit_takesNextCounterAndRejectsDuplicateOpId() {
        openInitializedRoom();
        SubmitResult first = submit(PendingStroke.dotOf(1f, 1f));
        SubmitResult second = submit(PendingStroke.dotOf(2f, 2f));

        assertEquals(1L, first.counters().get(0).longValue());
        assertEquals(2L, second.counters().get(0).longValue());
        assertFalse("opId 不能重复", first.opIds().get(0).equals(second.opIds().get(0)));
        assertEquals(2, dao.outboxCount(ROOM));
    }

    @Test
    public void ack_confirmsIntoStrokeTableAndIsIdempotent() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(5f, 5f));
        String opId = submitted.opIds().get(0);
        repository.reportConnectionState(ConnectionState.READY);

        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, opId)));
        assertEquals("ACK 后待发必须清空", 0, dao.outboxCount(ROOM));
        assertEquals(1, dao.strokeCount(ROOM));
        assertEquals(AckResult.DUPLICATE, repository.handleAck(new AckMessage(ROOM, opId)));
        assertEquals("重复 ACK 不能再插一笔", 1, dao.strokeCount(ROOM));
        assertTrue(repository.observeRoom(ROOM).getValue().isFullySynced());
    }

    @Test
    public void reopeningFindsOwnConfirmedStrokeAndPendingEraseHidesIt() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(5f, 5f));
        String opId = submitted.opIds().get(0);
        String ownId = strokeIdFor(opId);
        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, opId)));
        repository.closeRoom();
        repository.openRoom(ROOM);

        assertEquals(ownId, repository.observeBoard(ROOM).getValue().lastOwnStrokeId());
        assertTrue(submitErase(Collections.singletonList(ownId)).isSavedLocally());
        assertNull(repository.observeBoard(ROOM).getValue().lastOwnStrokeId());
    }

    @Test
    public void ackWithoutPayloadHash_isAcceptedPerProtocol() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(1f, 2f));
        String opId = submitted.opIds().get(0);

        // 协议 ACK 只有 roomId + opId，不带 payloadHash（见 docs/protocol.md）
        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, opId)));
        assertEquals(0, dao.outboxCount(ROOM));
        assertEquals(1, dao.strokeCount(ROOM));
    }

    @Test
    public void ackWithWrongRoomOrOperation_keepsPending() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(5f, 5f));
        String opId = submitted.opIds().get(0);

        assertNotEquals(AckResult.CONFIRMED,
                repository.handleAck(new AckMessage("other-room", opId)));
        assertNotEquals(AckResult.CONFIRMED,
                repository.handleAck(new AckMessage(ROOM, BoardLimits.opId(repository.deviceId(), 99L))));
        assertEquals(1, dao.outboxCount(ROOM));
        assertEquals(0, dao.strokeCount(ROOM));
    }

    @Test
    public void ackStorageFailure_reportsFailureAndKeepsPending() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(5f, 5f));

        dao.failNextWrite = true;
        assertEquals(AckResult.STORAGE_FAILED,
                repository.handleAck(new AckMessage(ROOM, submitted.opIds().get(0))));
        assertEquals("落库失败不能把待发删掉", 1, dao.outboxCount(ROOM));
    }

    @Test
    public void legacyPendingStrokeAndErase_upgradeTogetherBeforeReplay() {
        dao.upsertRoom(new cn.edu.btbu.whiteboard.data.db.RoomEntity(ROOM, null, true, 0L));
        String device = repository.deviceId();
        String addOpId = BoardLimits.opId(device, 1L);
        String eraseOpId = BoardLimits.opId(device, 2L);
        String validTarget = "00000000-0000-4000-8000-000000000102";
        PendingStroke dot = PendingStroke.dotOf(5f, 5f);
        Stroke oldStroke = new Stroke(addOpId, device, 1L, dot.color(), dot.width(), dot.points());
        OutboxEntity oldAdd = OutboxEntity.from(
                BoardUpdate.add(ROOM, addOpId, 1L, oldStroke, "old-add-hash"), 123L);
        oldAdd.retryCount = 2;
        oldAdd.nextRetryAt = 456L;
        dao.upsertOutbox(oldAdd);
        dao.upsertOutbox(OutboxEntity.from(
                BoardUpdate.erase(ROOM, eraseOpId, 2L, Arrays.asList(addOpId, validTarget),
                        "old-erase-hash"), 124L));

        repository.openRoom(ROOM);
        List<BoardUpdate> queued = repository.observeOutbox(ROOM).getValue();
        assertEquals(2, queued.size());
        BoardUpdate add = queued.get(0);
        BoardUpdate erase = queued.get(1);
        String newId = add.stroke().strokeId();
        assertNotEquals(addOpId, newId);
        InkStroke sharedStroke = new InkStroke(newId, device, 1L, dot.color(), dot.width(),
                Collections.singletonList(new InkPoint(5, 5)));
        assertEquals(addOpId, InkDelta.add(ROOM, sharedStroke).getOpId());
        assertEquals(eraseOpId, InkDelta.erase(ROOM, device, 2L, erase.erasedStrokeIds()).getOpId());
        assertEquals(2, erase.erasedCount());
        assertTrue(erase.erasedStrokeIds().contains(newId));
        assertTrue(erase.erasedStrokeIds().contains(validTarget));
        assertEquals(dot.points(), add.stroke().points());
        OutboxEntity storedAdd = dao.findOutbox(ROOM, addOpId);
        assertEquals(add, storedAdd.toBoardUpdate());
        assertEquals(erase, dao.findOutbox(ROOM, eraseOpId).toBoardUpdate());
        assertNotEquals("old-add-hash", storedAdd.payloadHash);
        assertEquals(123L, storedAdd.createdAt);
        assertEquals(2, storedAdd.retryCount);
        assertEquals(456L, storedAdd.nextRetryAt);

        repository.closeRoom();
        repository.openRoom(ROOM);
        assertEquals(queued, repository.observeOutbox(ROOM).getValue());
        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, addOpId)));
        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, eraseOpId)));
        assertEquals(0, dao.outboxCount(ROOM));
        assertEquals(0, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void reject_movesToFailedDraftAndKeepsBoardClean() {
        openInitializedRoom();
        SubmitResult submitted = submit(PendingStroke.dotOf(7f, 7f));
        String opId = submitted.opIds().get(0);

        assertEquals(RejectResult.DRAFTED, repository.handleReject(
                RejectMessage.permanent(ROOM, opId, "INVALID_COORDINATE", "坐标越界")));
        assertEquals(0, dao.outboxCount(ROOM));
        assertEquals(1, dao.failedDraftCount(ROOM));
        assertEquals("被拒操作不得进共享画布", 0, repository.observeBoard(ROOM).getValue().strokeCount());
        assertEquals(opId, repository.observeFailedDrafts(ROOM).getValue().get(0).opId());
        assertEquals(RejectResult.DUPLICATE, repository.handleReject(
                RejectMessage.permanent(ROOM, opId, "INVALID_COORDINATE", "坐标越界")));
    }

    @Test
    public void erase_splitsByHundredAndHidesStrokesOnlyAfterConfirm() {
        openInitializedRoom();
        List<String> strokeIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            SubmitResult result = submit(PendingStroke.dotOf(i, i));
            String opId = result.opIds().get(0);
            // 擦除按 strokeId 定位，不能拿 opId（协议见 docs/fixtures/erase-strokes.json）
            String strokeId = strokeIdFor(opId);
            repository.handleAck(new AckMessage(ROOM, opId));
            strokeIds.add(strokeId);
        }
        assertEquals(3, repository.observeBoard(ROOM).getValue().strokeCount());

        List<String> targets = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            targets.add("ghost-" + i);
        }
        targets.addAll(strokeIds);

        SubmitResult erased = submitErase(targets);

        assertEquals(SubmitResult.Status.SAVED_LOCALLY, erased.status());
        assertEquals("153 个编号按 100 拆成 2 条独立操作", 2, erased.opIds().size());
        assertEquals("待发 ERASE 也要立刻隐藏笔迹",
                0, repository.observeBoard(ROOM).getValue().strokeCount());
        assertEquals(2, dao.outboxCount(ROOM));
    }

    @Test
    public void mergeRemoteUpdate_appliesOnceAndIgnoresReplay() {
        openInitializedRoom();
        cn.edu.btbu.whiteboard.data.model.Stroke remote = new cn.edu.btbu.whiteboard.data.model.Stroke(
                "00000000-0000-4000-8000-0000000000d9", "device-b", 9L, 0xFF00FF00, 5f,
                Collections.singletonList(new cn.edu.btbu.whiteboard.data.model.StrokePoint(1f, 1f)));
        BoardUpdate update = BoardUpdate.add(ROOM, remote.strokeId(), remote.counter(), remote, "hash-b");

        assertEquals(ApplyResult.APPLIED, repository.mergeRemoteUpdate(update));
        assertEquals(ApplyResult.DUPLICATE, repository.mergeRemoteUpdate(update));
        assertEquals(1, dao.strokeCount(ROOM));
        assertEquals("远端计数要追上，避免本机撞号", 9L, dao.anyDeviceMeta().maxSeenCounter);
    }

    @Test
    public void snapshot_marksInitializedKeepsOutboxAndReplacesConfirmed() {
        repository.openRoom(ROOM);
        // 未初始化时不许写
        assertEquals(SubmitResult.Status.ROOM_NOT_INITIALIZED,
                submit(PendingStroke.dotOf(1f, 1f)).status());

        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0L, 0L)));
        assertTrue(dao.findRoom(ROOM).initialized);
        assertTrue("落库并置初始化后才可编辑",
                repository.observeRoom(ROOM).getValue().initialized());

        SubmitResult pending = submit(PendingStroke.dotOf(2f, 2f));
        assertTrue(pending.isSavedLocally());

        cn.edu.btbu.whiteboard.data.model.Stroke remote = new cn.edu.btbu.whiteboard.data.model.Stroke(
                "00000000-0000-4000-8000-0000000000d4", "device-b", 4L, 0xFF0000FF, 3f,
                Collections.singletonList(new cn.edu.btbu.whiteboard.data.model.StrokePoint(9f, 9f)));
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.singletonList(remote),
                Collections.singleton("00000000-0000-4000-8000-0000000000d1"), 4L, 1024L)));

        assertEquals("快照不许清掉待发", 1, dao.outboxCount(ROOM));
        assertEquals("快照笔迹 + 待发叠加", 2, repository.observeBoard(ROOM).getValue().strokeCount());
        assertEquals("快照里的最大计数要追上", 4L, dao.anyDeviceMeta().maxSeenCounter);
    }

    @Test
    public void oversizeSnapshot_isRejectedBeforeTouchingDb() {
        repository.openRoom(ROOM);
        assertEquals(ApplyResult.TOO_LARGE, repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0L,
                BoardLimits.MAX_SNAPSHOT_BYTES + 1L)));
        assertFalse(dao.findRoom(ROOM).initialized);
    }

    @Test
    public void closeRoom_blocksSubmissions() {
        openInitializedRoom();
        repository.closeRoom();
        assertEquals(SubmitResult.Status.ROOM_NOT_OPEN,
                submit(PendingStroke.dotOf(1f, 1f)).status());
    }

    // ------------------------------------------------------------ helpers

    private void openInitializedRoom() {
        repository.openRoom(ROOM);
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0L, 0L)));
        repository.reportConnectionState(ConnectionState.READY);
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

    private SubmitResult submit(PendingStroke stroke) {
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        repository.submitStroke(ROOM, stroke, holder::set);
        assertNotNull("提交未回调", holder.get());
        return holder.get();
    }

    private SubmitResult submitErase(List<String> ids) {
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        repository.submitErase(ROOM, ids, holder::set);
        assertNotNull("擦除提交未回调", holder.get());
        return holder.get();
    }

    /** 同步执行器：让 io.execute 直接在调用线程跑完，测试可立即断言。 */
    private static ExecutorService directExecutor() {
        return new AbstractExecutorService() {
            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return Collections.emptyList();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return true;
            }

            @Override
            public void execute(Runnable command) {
                command.run();
            }
        };
    }
}
