package cn.edu.btbu.whiteboard.data.db;

import android.content.Context;
import android.util.LruCache;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.concurrent.Executors;

/** 持久化白板数据与待发操作，使用显式迁移保留历史数据。 */
@Database(
        entities = {
                RoomEntity.class,
                AckReceiptEntity.class,
                StrokeEntity.class,
                StrokeTombstoneEntity.class,
                OutboxEntity.class,
                DeviceMetaEntity.class,
                FailedDraftEntity.class,
                FreeBoardEntity.class,
                ObjectOperationEntity.class,
                SharedBoardCheckpoint.class
        },
        version = 4,
        exportSchema = true)
public abstract class BoardDatabase extends RoomDatabase {

    public static final String DB_NAME = "whiteboard.db";

    private static volatile Thread writer;

    /** 所有写事务共用一条串行队列，避免并发分配计数撞号。 */
    public static final ExecutorService WRITE_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "board-db-writer");
        thread.setDaemon(true);
        writer = thread;
        return thread;
    });

    private final LruCache<String, ObjectBoardState> sharedObjectStates = new LruCache<>(4);

    public LruCache<String, ObjectBoardState> sharedObjectStates() {
        return sharedObjectStates;
    }

    /** Synchronous repository operations rejoin the writer without blocking it recursively. */
    public static <T> T onWriter(Supplier<T> action) {
        if (Thread.currentThread() == writer) return action.get();
        try {
            return WRITE_EXECUTOR.submit(action::get).get();
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            if (failed.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException(failed.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a database write", interrupted);
        }
    }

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

    public static final Migration MIGRATION_3_4 = new Migration(3, 4) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS ack_receipt "
                    + "(room_id TEXT NOT NULL, op_id TEXT NOT NULL, PRIMARY KEY(room_id, op_id))");
            db.execSQL("ALTER TABLE free_board ADD COLUMN is_shared INTEGER NOT NULL DEFAULT 0");
            db.execSQL("UPDATE free_board SET is_shared = 1 WHERE board_id LIKE 'shared:%'");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_outbox_room_id_counter ON outbox (room_id, counter)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_room_initialized_last_opened_at ON room (initialized, last_opened_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_failed_draft_room_id_failed_at ON failed_draft (room_id, failed_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_free_board_is_shared_last_opened_at ON free_board (is_shared, last_opened_at)");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_object_operation_board_id_device_id_counter ON object_operation (board_id, device_id, counter)");
        }
    };

    private static volatile BoardDatabase instance;

    public static BoardDatabase open(@NonNull Context context, String name) {
        return Room.databaseBuilder(context.getApplicationContext(), BoardDatabase.class, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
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
