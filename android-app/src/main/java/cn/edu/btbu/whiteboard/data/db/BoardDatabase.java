package cn.edu.btbu.whiteboard.data.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 张10 · BoardDatabase：注册五张业务表 + 失败草稿表，创建应用私有目录里的持久库。
 *
 * <p>要点：</p>
 * <ul>
 *   <li><b>不注册 destructive migration</b>：本地库里有未确认的待发操作，
 *       版本不匹配就清库等于丢数据（T05 直接不通过）。改表结构时写正式的 Migration。</li>
 *   <li>单例 + 单线程写队列：同一时刻只有一个事务在写，配合 {@code runInTransaction}
 *       保证“分配计数 + 写 outbox”不会被并发打乱。</li>
 *   <li>{@code exportSchema = true}，schema 目录由 android-app/build.gradle 的
 *       {@code room.schemaLocation} 指定（李06），用于答辩时展示表结构演进。</li>
 * </ul>
 */
@Database(
        entities = {
                RoomEntity.class,
                StrokeEntity.class,
                StrokeTombstoneEntity.class,
                OutboxEntity.class,
                DeviceMetaEntity.class,
                FailedDraftEntity.class
        },
        version = 1,
        exportSchema = true)
public abstract class BoardDatabase extends RoomDatabase {

    public static final String DB_NAME = "whiteboard.db";

    /** 所有写事务共用一条串行队列，避免并发分配计数撞号。 */
    public static final ExecutorService WRITE_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "board-db-writer");
        thread.setDaemon(true);
        return thread;
    });

    public abstract BoardDao boardDao();

    private static volatile BoardDatabase instance;

    public static BoardDatabase getInstance(@NonNull Context context) {
        if (instance == null) {
            synchronized (BoardDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                                    context.getApplicationContext(),
                                    BoardDatabase.class,
                                    DB_NAME)
                            // 先不写 migration：库结构首次定版，改动时必须补正式迁移脚本。
                            .build();
                }
            }
        }
        return instance;
    }

    /** 仅测试用：释放单例，避免多个测试共用同一个文件库。 */
    public static void resetInstanceForTest() {
        synchronized (BoardDatabase.class) {
            if (instance != null) {
                instance.close();
                instance = null;
            }
        }
    }
}
