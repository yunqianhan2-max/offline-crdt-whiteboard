package cn.edu.btbu.whiteboard.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import cn.edu.btbu.whiteboard.data.db.BoardDao;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.DeviceMetaEntity;
import cn.edu.btbu.whiteboard.data.db.OutboxEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeEntity;
import cn.edu.btbu.whiteboard.data.db.StrokeTombstoneEntity;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 张11 · Room 事务回滚测试（instrumentation，需真机或模拟器）。
 *
 * <p>验证方案 p7 的原子边界：<b>“分配计数 + 写待发”必须同生同灭</b>。
 * 注入一次失败，检查计数、outbox、笔迹三者全部回滚——这是 T10 的本机部分证据，
 * 也是答辩里“为什么不会撞号/不会假保存”的直接依据。</p>
 */
@RunWith(AndroidJUnit4.class)
public class RoomTransactionTest {

    private static final String ROOM = "room-1";
    private static final String DEVICE = "device-a";

    private BoardDatabase database;
    private BoardDao dao;

    @Before
    public void setUp() {
        database = Room.inMemoryDatabaseBuilder(
                        ApplicationProvider.getApplicationContext(),
                        BoardDatabase.class)
                .allowMainThreadQueries()
                .build();
        dao = database.boardDao();
    }

    @After
    public void tearDown() {
        database.close();
    }

    @Test
    public void committedTransaction_persistsCounterOutboxAndStrokeTogether() {
        dao.upsertDeviceMeta(new DeviceMetaEntity(DEVICE, 7L, 0L));
        BoardUpdate update = updateOf(8L);

        database.runInTransaction(() -> {
            dao.updateMaxSeenCounter(DEVICE, 8L);
            dao.upsertOutbox(OutboxEntity.from(update, 100L));
            dao.upsertStroke(StrokeEntity.from(ROOM, update.stroke(), 100L));
        });

        assertEquals(8L, dao.findDeviceMeta(DEVICE).maxSeenCounter);
        assertEquals(1, dao.outboxCount(ROOM));
        assertEquals(1, dao.strokeCount(ROOM));
        assertEquals("原样读回的 opId 必须不变",
                update.opId(), dao.findOutbox(ROOM, update.opId()).toBoardUpdate().opId());
    }

    @Test
    public void failedTransaction_rollsBackCounterOutboxAndStroke() {
        dao.upsertDeviceMeta(new DeviceMetaEntity(DEVICE, 7L, 0L));
        BoardUpdate update = updateOf(8L);

        try {
            database.runInTransaction(() -> {
                dao.updateMaxSeenCounter(DEVICE, 8L);
                dao.upsertOutbox(OutboxEntity.from(update, 100L));
                dao.upsertStroke(StrokeEntity.from(ROOM, update.stroke(), 100L));
                throw new IllegalStateException("注入落库失败，模拟磁盘/数据库异常");
            });
            fail("事务应当抛出异常");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }

        assertEquals("计数必须回滚，否则重开后计数会跳号",
                7L, dao.findDeviceMeta(DEVICE).maxSeenCounter);
        assertEquals("待发必须回滚，否则会出现一条从未保存成功的操作",
                0, dao.outboxCount(ROOM));
        assertEquals("笔迹必须回滚，否则会出现未确认就进入已确认表的笔迹",
                0, dao.strokeCount(ROOM));
    }

    @Test
    public void tombstoneBeforeStroke_stillHidesTheLateOldStroke() {
        String lateStrokeId = "00000000-0000-4000-8000-0000000000c9";
        dao.insertTombstone(new StrokeTombstoneEntity(ROOM, lateStrokeId, "device-a:4", 50L));
        dao.upsertStroke(StrokeEntity.from(ROOM, strokeOf(lateStrokeId, 9L, "device-b"), 60L));

        assertEquals(1, dao.strokeCount(ROOM));
        assertEquals(1, dao.tombstoneCount(ROOM));
        List<StrokeTombstoneEntity> tombstones = dao.tombstones(ROOM);
        assertTrue("墓碑先到、旧笔后到，重读时依然命中擦除集合",
                tombstones.stream().anyMatch(t -> lateStrokeId.equals(t.strokeId)));
    }

    @Test
    public void replaceConfirmed_isAtomicAndLeavesOutboxAlone() {
        dao.upsertDeviceMeta(new DeviceMetaEntity(DEVICE, 3L, 0L));
        BoardUpdate pending = updateOf(4L);
        dao.upsertOutbox(OutboxEntity.from(pending, 100L));
        dao.upsertStroke(StrokeEntity.from(ROOM, strokeOf("00000000-0000-4000-8000-0000000000b1", 1L, "device-b"), 10L));

        dao.replaceConfirmed(
                ROOM,
                Collections.singletonList(StrokeEntity.from(ROOM, strokeOf("00000000-0000-4000-8000-0000000000b2", 2L, "device-b"), 20L)),
                Collections.singletonList(new StrokeTombstoneEntity(ROOM,
                        "00000000-0000-4000-8000-0000000000b1",
                        "00000000-0000-4000-8000-0000000000b2", 20L)));

        assertEquals(1, dao.strokeCount(ROOM));
        assertEquals(1, dao.tombstoneCount(ROOM));
        assertEquals("快照替换不得清掉待发操作", 1, dao.outboxCount(ROOM));
    }

    // ------------------------------------------------------------ helpers

    private static BoardUpdate updateOf(long counter) {
        String opId = cn.edu.btbu.whiteboard.data.BoardLimits.opId(DEVICE, counter);
        // strokeId 必须是独立的随机 UUID，不能复用 opId（协议要求，见 docs/fixtures/add-stroke.json）
        Stroke stroke = strokeOf(UUID.randomUUID().toString(), counter, DEVICE);
        return BoardUpdate.add(ROOM, opId, counter, stroke, "hash-" + counter);
    }

    private static Stroke strokeOf(String strokeId, long counter, String deviceId) {
        return new Stroke(strokeId, deviceId, counter, Stroke.DEFAULT_COLOR, Stroke.DEFAULT_WIDTH,
                Collections.singletonList(new StrokePoint(10f, 20f, 1f)));
    }
}
