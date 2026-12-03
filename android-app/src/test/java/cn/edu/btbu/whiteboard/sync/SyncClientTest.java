package cn.edu.btbu.whiteboard.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.memory.InMemoryBoardRepository;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 张16 · SyncClient 会话测试（纯 JVM，用假通道驱动）。
 *
 * <p>覆盖：JOIN 发送、SNAPSHOT 落库后转 READY、远端增量合并、协议 ACK 清待发、
 * REJECT 进草稿、非法报文被丢弃但不打断会话、连接失败置 ERROR。</p>
 */
public class SyncClientTest {

    private static final String ROOM = "42";
    private static final String ROOM_B = "43";
    /** 协议要求 deviceId 是固定小写 UUID，JOIN 编码会校验。 */
    private static final String DEVICE = "10000000-0000-4000-8000-000000000001";
    private static final String WS_URL = "ws://127.0.0.1:8080/ws/board";

    private InMemoryBoardRepository repository;
    private FakeTransport transport;
    private ManualScheduler scheduler;
    private SyncClient client;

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
        repository = InMemoryBoardRepository.forPreview(DEVICE);
        transport = new FakeTransport();
        scheduler = new ManualScheduler();
        client = new SyncClient(repository, transport, WS_URL, directExecutor(), Runnable::run,
                scheduler, new ReconnectPolicy(100L, 1_000L, 0, new java.util.Random(1)),
                50L, 60L);
    }

    @After
    public void tearDown() {
        client.close();
        repository.shutdown();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void open_sendsJoinWithRoomAndDevice() {
        client.open(ROOM);

        assertEquals(WS_URL, transport.url);
        assertNotNull("应当挂上监听器", transport.listener);
        assertEquals(SyncClient.State.CONNECTING, client.state());

        transport.listener.onOpen();

        assertEquals(1, transport.sent.size());
        String join = transport.sent.get(0);
        assertTrue(join.contains("\"type\":\"JOIN\""));
        assertTrue(join.contains("\"roomId\":\"" + ROOM + "\""));
        assertTrue(join.contains("\"deviceId\":\"" + DEVICE + "\""));
        assertEquals(SyncClient.State.SYNCING, client.state());
    }

    @Test
    public void snapshot_isAppliedAndSessionBecomesReady() {
        client.open(ROOM);
        transport.listener.onOpen();

        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        assertTrue(repository.observeRoom(ROOM).getValue().initialized());
        assertEquals(SyncClient.State.READY, client.state());
        assertEquals(ConnectionState.READY,
                repository.observeRoom(ROOM).getValue().connectionState());
    }

    @Test
    public void remoteUpdate_isMergedIntoBoard() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        transport.listener.onMessage(addStrokeJson());

        assertEquals(1, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void ackWithoutPayloadHash_clearsPendingQueue() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        SubmitResult submitted = submitAndWait(PendingStroke.dotOf(10f, 20f));
        assertEquals(1, repository.observeRoom(ROOM).getValue().pendingCount());

        String opId = submitted.opIds().get(0);
        // 协议原文形态：只有 roomId + opId
        String ack = "{\"version\":1,\"type\":\"ACK\",\"roomId\":\"" + ROOM
                + "\",\"opId\":\"" + opId + "\"}";
        transport.listener.onMessage(ack);

        assertEquals("协议 ACK 必须能清掉待发", 0,
                repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals(1, repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void reject_movesPendingIntoFailedDraft() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        SubmitResult submitted = submitAndWait(PendingStroke.dotOf(1f, 2f));
        String opId = submitted.opIds().get(0);

        String reject = "{\"version\":1,\"type\":\"REJECT\",\"roomId\":\"" + ROOM
                + "\",\"opId\":\"" + opId + "\",\"code\":\"INVALID_COORDINATE\","
                + "\"reason\":\"坐标越界\",\"retryable\":false}";
        transport.listener.onMessage(reject);

        assertEquals(0, repository.observeRoom(ROOM).getValue().pendingCount());
        assertEquals(1, repository.observeRoom(ROOM).getValue().failedDraftCount());
        assertEquals("被拒操作不得留在画布", 0,
                repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void malformedMessage_isDroppedWithoutKillingSession() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        transport.listener.onMessage("{oops");

        assertEquals("会话应继续可用", SyncClient.State.READY, client.state());
        assertNotNull(client.lastError());
        assertTrue(client.lastError().contains("丢弃"));
    }

    @Test
    public void connectionFailure_entersReconnectingAndClosesTransport() {
        client.open(ROOM);
        transport.listener.onOpen();

        transport.listener.onFailure(new IOException("boom"), null);

        assertEquals("失败后应进入重连等待，而不是停在 FAILED",
                SyncClient.State.RECONNECTING, client.state());
        assertEquals(ConnectionState.CONNECTING,
                repository.observeRoom(ROOM).getValue().connectionState());
        assertTrue("失败后应先断开旧通道", transport.closed);
    }

    // ------------------------------------------------------------ 张17：待发队列补发

    @Test
    public void pendingOutbox_isSentAfterSnapshot() {
        openInitializedRepository();
        SubmitResult submitted = submitAndWait(PendingStroke.dotOf(10f, 20f));
        String opId = submitted.opIds().get(0);

        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        assertEquals("JOIN + 一条补发", 2, transport.sent.size());
        String flushed = transport.sent.get(1);
        assertTrue(flushed.contains("\"type\":\"UPDATE\""));
        assertTrue(flushed.contains(opId));
    }

    @Test
    public void allPendingAreSentInCounterOrder() {
        openInitializedRepository();
        SubmitResult first = submitAndWait(PendingStroke.dotOf(1f, 1f));
        SubmitResult second = submitAndWait(PendingStroke.dotOf(2f, 2f));

        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        assertEquals("JOIN + 两条补发", 3, transport.sent.size());
        assertTrue(transport.sent.get(1).contains(first.opIds().get(0)));
        assertTrue(transport.sent.get(2).contains(second.opIds().get(0)));
    }

    @Test
    public void newSubmissionAfterReady_isSentImmediately() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));
        int afterSnapshot = transport.sent.size();

        SubmitResult submitted = submitAndWait(PendingStroke.dotOf(3f, 3f));

        assertEquals(afterSnapshot + 1, transport.sent.size());
        assertTrue(transport.sent.get(transport.sent.size() - 1)
                .contains(submitted.opIds().get(0)));
    }

    @Test
    public void acknowledgedOp_isNotResentInSameSession() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));
        SubmitResult first = submitAndWait(PendingStroke.dotOf(5f, 5f));
        String opId = first.opIds().get(0);

        transport.listener.onMessage(ackJson(opId));
        int sentBefore = countUpdatesFor(opId);

        // 再写一笔会刷新待发队列，已确认的那条不应重发
        submitAndWait(PendingStroke.dotOf(6f, 6f));

        assertEquals("同一次会话里已确认的操作不应重发", sentBefore, countUpdatesFor(opId));
    }

    // ------------------------------------------------------------ 张19：缓冲 / 超时 / 重连

    @Test
    public void updatesBeforeSnapshot_areBufferedAndReplayed() {
        client.open(ROOM);
        transport.listener.onOpen();

        transport.listener.onMessage(addStrokeJson());
        assertEquals("快照到达前不应落库", 0,
                repository.observeBoard(ROOM).getValue().strokeCount());

        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));
        assertEquals("快照 APPLIED 后应按到达顺序重放缓冲", 1,
                repository.observeBoard(ROOM).getValue().strokeCount());
    }

    @Test
    public void bufferOverflow_stopsSessionAndSchedulesReconnect() {
        client.open(ROOM);
        transport.listener.onOpen();

        for (int i = 0; i < 200; i++) {
            transport.listener.onMessage(addStrokeJson());
        }
        assertEquals("未超上限时仍在等快照", SyncClient.State.SYNCING, client.state());

        transport.listener.onMessage(addStrokeJson());   // 第 201 条触发溢出

        assertEquals("缓冲溢出必须停会话而不是丢数据",
                SyncClient.State.RECONNECTING, client.state());
        assertTrue("溢出后应安排重连", scheduler.pending() > 0);
    }

    @Test
    public void snapshotTimeout_triggersReconnect() {
        client.open(ROOM);
        transport.listener.onOpen();
        int connectsBefore = transport.connectCount;

        scheduler.runAll();   // 快照超时（50ms）触发

        assertEquals(SyncClient.State.RECONNECTING, client.state());

        scheduler.runAll();   // 退避任务到点，重新连接
        assertEquals(connectsBefore + 1, transport.connectCount);
    }

    @Test
    public void reconnectNow_reconnectsWithoutWaitingForBackoff() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onFailure(new IOException("boom"), null);
        int connectsBefore = transport.connectCount;

        client.reconnectNow();

        assertEquals("网络恢复应立即重连", connectsBefore + 1, transport.connectCount);
    }

    @Test
    public void ackTimeout_reconnectsWhenPendingNotCleared() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));
        submitAndWait(PendingStroke.dotOf(7f, 8f));   // 发出待发并启动 ACK 看门狗

        scheduler.runAll();   // ACK 超时（60ms）

        assertEquals("ACK 超时应重连补发", SyncClient.State.RECONNECTING, client.state());
    }

    // ------------------------------------------------------------ 张20：会话隔离与重试

    @Test
    public void roomSwitch_discardsCallbacksFromOldSession() {
        client.open(ROOM);
        SyncTransport.Listener oldSession = transport.listener;
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        client.open(ROOM_B);   // 切房：开新代次

        oldSession.onMessage(addStrokeJson());
        oldSession.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        assertEquals("旧房间的回调不得写进新房间", 0,
                repository.observeBoard(ROOM_B).getValue().strokeCount());
    }

    @Test
    public void reconnectNow_isNoOpWhileConnectingOrReady() {
        client.open(ROOM);
        assertEquals(1, transport.connectCount);

        client.reconnectNow();   // CONNECTING 阶段不重复建连
        assertEquals(1, transport.connectCount);

        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));
        client.reconnectNow();   // READY 阶段不打扰现有连接
        assertEquals(1, transport.connectCount);
    }

    @Test
    public void lateCallbacksFromPreviousEpoch_areIgnoredAfterReconnect() {
        client.open(ROOM);
        SyncTransport.Listener firstSession = transport.listener;
        firstSession.onOpen();
        firstSession.onFailure(new IOException("boom"), null);

        scheduler.runAll();   // 退避到点，建立第二次连接
        assertEquals(2, transport.connectCount);

        firstSession.onMessage(addStrokeJson());

        assertEquals("旧代次的增量必须丢弃", 0,
                repository.observeBoard(ROOM).getValue().strokeCount());
        assertEquals(SyncClient.State.CONNECTING, client.state());
    }

    @Test
    public void bufferedUpdates_areReplayedInCounterOrder() {
        client.open(ROOM);
        transport.listener.onOpen();

        transport.listener.onMessage(addStrokeJson(9L, "00000000-0000-4000-8000-000000000102"));
        transport.listener.onMessage(addStrokeJson(10L, "00000000-0000-4000-8000-000000000103"));
        assertEquals("快照前不应落库", 0,
                repository.observeBoard(ROOM).getValue().strokeCount());

        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        var board = repository.observeBoard(ROOM).getValue();
        assertEquals(2, board.strokeCount());
        assertEquals("按到达顺序重放", "00000000-0000-4000-8000-000000000102",
                board.visibleStrokes().get(0).strokeId());
        assertEquals("00000000-0000-4000-8000-000000000103",
                board.visibleStrokes().get(1).strokeId());
    }

    // ------------------------------------------------------------ 安卓补发补丁回归

    @Test
    public void opsThatFailedToSend_areRetriedAfterFirstAck() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        // 第一笔正常发出
        SubmitResult first = submitAndWait(PendingStroke.dotOf(1f, 1f));
        String op1 = first.opIds().get(0);

        // 模拟发送队列满：后两笔发不出去
        transport.failUpdates = true;
        SubmitResult second = submitAndWait(PendingStroke.dotOf(2f, 2f));
        SubmitResult third = submitAndWait(PendingStroke.dotOf(3f, 3f));
        transport.failUpdates = false;

        assertEquals("只有第一笔真正发出去了", 1, countUpdates());

        // 只收到第一笔的保存回执
        transport.listener.onMessage(ackJson(op1));

        assertEquals("收到 ACK 后必须把剩下两笔补发出去", 3, countUpdates());
        assertEquals(1, countUpdatesFor(second.opIds().get(0)));
        assertEquals(1, countUpdatesFor(third.opIds().get(0)));
    }

    @Test
    public void pendingAfterAck_keepsWatchdogAlive() {
        client.open(ROOM);
        transport.listener.onOpen();
        transport.listener.onMessage(ProtocolCodec.emptySnapshotJson(ROOM));

        SubmitResult first = submitAndWait(PendingStroke.dotOf(4f, 4f));

        transport.failUpdates = true;
        submitAndWait(PendingStroke.dotOf(5f, 5f));   // 发不出去
        transport.listener.onMessage(ackJson(first.opIds().get(0)));

        assertTrue("队列里还有待发时，ACK 看门狗不能撤",
                scheduler.pending() > 0);
    }

    // ------------------------------------------------------------ helpers

    private int countUpdates() {
        int count = 0;
        for (String text : transport.sent) {
            if (text.contains("\"type\":\"UPDATE\"")) {
                count++;
            }
        }
        return count;
    }

    /** 模拟“上一次会话已经落过快照”，这样离线提交才有合法房间可用。 */
    private void openInitializedRepository() {
        repository.openRoom(ROOM);
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0L, 0L)));
    }

    private String ackJson(String opId) {
        return "{\"version\":1,\"type\":\"ACK\",\"roomId\":\"" + ROOM + "\",\"opId\":\"" + opId + "\"}";
    }

    private int countUpdatesFor(String opId) {
        int count = 0;
        for (String text : transport.sent) {
            if (text.contains("\"type\":\"UPDATE\"") && text.contains(opId)) {
                count++;
            }
        }
        return count;
    }

    private String addStrokeJson() {
        return addStrokeJson(9L, "00000000-0000-4000-8000-000000000102");
    }

    /** 生成一条来自 device ...0002 的 ADD 报文（counter 与 strokeId 可指定）。 */
    private String addStrokeJson(long counter, String strokeId) {
        String deviceId = "20000000-0000-4000-8000-000000000002";
        return "{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"" + ROOM + "\","
                + "\"opId\":\"" + deviceId + ":" + counter + "\","
                + "\"deviceId\":\"" + deviceId + "\",\"counter\":" + counter + ","
                + "\"delta\":{\"kind\":\"ADD\",\"stroke\":{"
                + "\"strokeId\":\"" + strokeId + "\",\"deviceId\":\"" + deviceId + "\","
                + "\"orderCounter\":" + counter + ",\"colorArgb\":-15374912,\"width\":4,"
                + "\"points\":[[120,204],[152,180]]}}}";
    }

    private SubmitResult submitAndWait(PendingStroke stroke) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        repository.submitStroke(ROOM, stroke, result -> {
            holder.set(result);
            latch.countDown();
        });
        try {
            assertTrue("提交超时", latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        assertNotNull(holder.get());
        return holder.get();
    }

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

    /** 假通道：记录发送内容，由测试直接触发回调。 */
    private static final class FakeTransport implements SyncTransport {

        String url;
        Listener listener;
        final List<String> sent = new ArrayList<>();
        boolean closed;
        int connectCount;
        /** 模拟发送队列满：为 true 时 UPDATE 发送失败且不记录。 */
        boolean failUpdates;

        @Override
        public void connect(String url, Listener listener) {
            this.url = url;
            this.listener = listener;
            this.closed = false;
            this.connectCount++;
        }

        @Override
        public boolean send(String text) {
            if (failUpdates && text.contains("\"type\":\"UPDATE\"")) {
                // 模拟发送队列满 / 连接已断
                return false;
            }
            sent.add(text);
            return true;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** 手动时钟：测试自己决定何时触发定时任务。 */
    private static final class ManualScheduler implements Scheduler {

        private final List<Task> tasks = new ArrayList<>();

        @Override
        public Scheduler.Handle schedule(Runnable task, long delayMillis) {
            Task scheduled = new Task(task);
            tasks.add(scheduled);
            return scheduled;
        }

        int pending() {
            int count = 0;
            for (Task task : tasks) {
                if (!task.cancelled) {
                    count++;
                }
            }
            return count;
        }

        /** 触发本次调用前已排队的任务；期间新排的任务留到下一次。 */
        void runAll() {
            List<Task> snapshot = new ArrayList<>(tasks);
            tasks.clear();
            for (Task task : snapshot) {
                if (!task.cancelled) {
                    task.runnable.run();
                }
            }
        }

        private static final class Task implements Scheduler.Handle {

            private final Runnable runnable;
            private volatile boolean cancelled;

            Task(Runnable runnable) {
                this.runnable = runnable;
            }

            @Override
            public void cancel() {
                cancelled = true;
            }
        }
    }
}
