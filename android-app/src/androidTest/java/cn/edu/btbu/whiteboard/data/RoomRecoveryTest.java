package cn.edu.btbu.whiteboard.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import cn.edu.btbu.whiteboard.data.db.BoardDao;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.AckResult;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 张22 · 强停重开恢复测试（instrumentation，跑在真机/模拟器上）。
 *
 * <p>用<b>真实文件库</b>（不是内存库）验证 T05 的核心断言：写库 → 关闭数据库
 * → 重新打开同一文件 → 已确认笔迹、待发操作、原 opId、设备计数都还在。</p>
 *
 * <p>运行：</p>
 * <pre>
 * ./gradlew :android-app:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=cn.edu.btbu.whiteboard.data.RoomRecoveryTest
 * </pre>
 */
@RunWith(AndroidJUnit4.class)
public class RoomRecoveryTest {

    private static final String ROOM = "recovery-room";
    private static final String DB_NAME = "recovery-test.db";

    private Context context;
    private File databaseFile;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        BoardDatabase.resetInstanceForTest();
        databaseFile = context.getDatabasePath(DB_NAME);
        deleteDatabase();
    }

    @After
    public void tearDown() {
        deleteDatabase();
    }

    @Test
    public void confirmedStrokeAndPendingOp_surviveReopenWithSameOpId() {
        BoardDatabase database = open();
        BoardDao dao = database.boardDao();
        RoomBoardRepository repository = newRepository(dao, database);

        repository.openRoom(ROOM);
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(emptySnapshot()));

        // 第一笔：提交并确认，落到 stroke 表
        SubmitResult confirmed = submit(repository, PendingStroke.dotOf(10f, 20f));
        assertEquals(AckResult.CONFIRMED,
                repository.handleAck(new AckMessage(ROOM, confirmed.opIds().get(0))));
        assertEquals(1, dao.strokeCount(ROOM));

        // 第二笔：只落库、不确认，留在 outbox
        SubmitResult pending = submit(repository, PendingStroke.dotOf(30f, 40f));
        String pendingOpId = pending.opIds().get(0);
        long pendingCounter = pending.counters().get(0);
        assertEquals(1, dao.outboxCount(ROOM));
        long maxSeenBeforeClose = dao.anyDeviceMeta().maxSeenCounter;

        repository.shutdown();
        database.close();

        // ---- 模拟强停后重开：同一文件重新打开 ----
        BoardDatabase reopened = open();
        BoardDao reopenedDao = reopened.boardDao();

        assertEquals("已确认笔迹必须恢复", 1, reopenedDao.strokeCount(ROOM));
        assertEquals("待发操作必须恢复", 1, reopenedDao.outboxCount(ROOM));

        var recovered = reopenedDao.findOutbox(ROOM, pendingOpId);
        assertNotNull("原 opId 必须能查到", recovered);
        assertEquals("待发载荷里的 opId 不能变", pendingOpId, recovered.toBoardUpdate().opId());
        assertEquals("计数必须一致", pendingCounter, recovered.counter);
        assertEquals("设备计数不能回退", maxSeenBeforeClose, reopenedDao.anyDeviceMeta().maxSeenCounter);

        assertTrue("房间应保持已初始化，可离线打开",
                reopenedDao.findRoom(ROOM).initialized);

        reopened.close();
    }

    @Test
    public void erasureStaysHiddenAfterReopen() {
        BoardDatabase database = open();
        BoardDao dao = database.boardDao();
        RoomBoardRepository repository = newRepository(dao, database);

        repository.openRoom(ROOM);
        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(emptySnapshot()));

        SubmitResult confirmed = submit(repository, PendingStroke.dotOf(1f, 1f));
        assertEquals(SubmitResult.Status.SAVED_LOCALLY, confirmed.status());
        String addOpId = confirmed.opIds().get(0);
        String strokeId = dao.findOutbox(ROOM, addOpId).toBoardUpdate().stroke().strokeId();
        assertEquals(AckResult.CONFIRMED, repository.handleAck(new AckMessage(ROOM, addOpId)));

        SubmitResult erase = submitErase(repository, Collections.singletonList(strokeId));
        assertEquals(SubmitResult.Status.SAVED_LOCALLY, erase.status());
        assertEquals(AckResult.CONFIRMED,
                repository.handleAck(new AckMessage(ROOM, erase.opIds().get(0))));
        assertEquals("确认擦除后应留下墓碑", 1, dao.tombstoneCount(ROOM));

        repository.shutdown();
        database.close();

        BoardDatabase reopened = open();
        assertTrue("墓碑必须恢复，旧笔不能复活",
                reopened.boardDao().findTombstone(ROOM, strokeId) != null);
        reopened.close();
    }

    // ------------------------------------------------------------ helpers

    private BoardDatabase open() {
        return Room.databaseBuilder(context, BoardDatabase.class, DB_NAME).build();
    }

    private RoomBoardRepository newRepository(BoardDao dao, BoardDatabase database) {
        return new RoomBoardRepository(dao, database::runInTransaction,
                new CanonicalUpdateHasher(), Runnable::run, directExecutor());
    }

    private static RoomSnapshot emptySnapshot() {
        return new RoomSnapshot(ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0L, 0L);
    }

    private SubmitResult submit(RoomBoardRepository repository, PendingStroke stroke) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        repository.submitStroke(ROOM, stroke, result -> {
            holder.set(result);
            latch.countDown();
        });
        await(latch);
        return holder.get();
    }

    private SubmitResult submitErase(RoomBoardRepository repository, List<String> strokeIds) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<SubmitResult> holder = new AtomicReference<>();
        repository.submitErase(ROOM, strokeIds, result -> {
            holder.set(result);
            latch.countDown();
        });
        await(latch);
        return holder.get();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("提交回调超时", latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private void deleteDatabase() {
        BoardDatabase.resetInstanceForTest();
        if (databaseFile != null && databaseFile.exists()) {
            // Room 还会留下 -wal / -shm
            File parent = databaseFile.getParentFile();
            if (parent != null) {
                for (String suffix : new String[]{"", "-wal", "-shm"}) {
                    File file = new File(databaseFile.getPath() + suffix);
                    if (file.exists()) {
                        file.delete();
                    }
                }
            }
            databaseFile.delete();
        }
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
}
