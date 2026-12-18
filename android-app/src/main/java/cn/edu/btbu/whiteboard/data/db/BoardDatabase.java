package cn.edu.btbu.whiteboard.data.db;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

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
                FailedDraftEntity.class,
                FreeBoardEntity.class,
                ObjectOperationEntity.class,
                SharedBoardCheckpoint.class
        },
        version = 3,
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
    public abstract FreeBoardDao freeBoardDao();

    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `free_board` (`board_id` TEXT NOT NULL, "
                    + "`title` TEXT NOT NULL, `last_opened_at` INTEGER NOT NULL, "
                    + "`favorite` INTEGER NOT NULL, PRIMARY KEY(`board_id`))");
            db.execSQL("CREATE TABLE IF NOT EXISTS `object_operation` (`board_id` TEXT NOT NULL, "
                    + "`counter` INTEGER NOT NULL, `device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, "
                    + "PRIMARY KEY(`board_id`, `counter`, `device_id`), "
                    + "FOREIGN KEY(`board_id`) REFERENCES `free_board`(`board_id`) ON UPDATE NO ACTION ON DELETE CASCADE)");
        }
    };

    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `shared_board_checkpoint` (`board_id` TEXT NOT NULL, "
                    + "`cursor` INTEGER NOT NULL, `uploaded` INTEGER NOT NULL, PRIMARY KEY(`board_id`), "
                    + "FOREIGN KEY(`board_id`) REFERENCES `free_board`(`board_id`) ON UPDATE NO ACTION ON DELETE CASCADE)");
        }
    };

    private static volatile BoardDatabase instance;

    public static BoardDatabase open(@NonNull Context context, String name) {
        return Room.databaseBuilder(context.getApplicationContext(), BoardDatabase.class, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build();
    }

    public static BoardDatabase getInstance(@NonNull Context context) {
        if (instance == null) {
            synchronized (BoardDatabase.class) {
                if (instance == null) {
                    instance = open(context, DB_NAME);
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
