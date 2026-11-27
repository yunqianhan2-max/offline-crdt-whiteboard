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
    /** 协议要求 deviceId 是固定小写 UUID，JOIN 编码会校验。 */
    private static final String DEVICE = "10000000-0000-4000-8000-000000000001";
    private static final String WS_URL = "ws://127.0.0.1:8080/ws/board";

    private InMemoryBoardRepository repository;
    private FakeTransport transport;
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
        client = new SyncClient(repository, transport, WS_URL, directExecutor());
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
    public void connectionFailure_marksErrorAndClosesSession() {
        client.open(ROOM);
        transport.listener.onOpen();

        transport.listener.onFailure(new IOException("boom"), null);

        assertEquals(SyncClient.State.FAILED, client.state());
        assertEquals(ConnectionState.ERROR,
                repository.observeRoom(ROOM).getValue().connectionState());
        assertTrue("失败后应主动断开通道", transport.closed);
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

    // ------------------------------------------------------------ helpers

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
        return "{\"version\":1,\"type\":\"UPDATE\",\"roomId\":\"" + ROOM + "\","
                + "\"opId\":\"20000000-0000-4000-8000-000000000002:9\","
                + "\"deviceId\":\"20000000-0000-4000-8000-000000000002\",\"counter\":9,"
                + "\"delta\":{\"kind\":\"ADD\",\"stroke\":{"
                + "\"strokeId\":\"00000000-0000-4000-8000-000000000102\","
                + "\"deviceId\":\"20000000-0000-4000-8000-000000000002\",\"orderCounter\":9,"
                + "\"colorArgb\":-15374912,\"width\":4,"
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

        @Override
        public void connect(String url, Listener listener) {
            this.url = url;
            this.listener = listener;
        }

        @Override
        public void send(String text) {
            sent.add(text);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
