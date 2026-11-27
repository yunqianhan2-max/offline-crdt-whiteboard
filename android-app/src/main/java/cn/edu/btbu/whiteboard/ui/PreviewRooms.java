package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.room.Room;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.CanonicalUpdateHasher;
import cn.edu.btbu.whiteboard.data.RoomBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;

/** 本机试写使用独立的 Room 文件库，待发记录留在试写库内。 */
public final class PreviewRooms {
    private static final String LOCAL_DB_NAME = "whiteboard-local.db";

    private final LocalRoomStore localRooms;
    private final BoardRepository repository;

    public PreviewRooms(Context context) {
        BoardDatabase database = Room.databaseBuilder(context.getApplicationContext(),
                BoardDatabase.class, LOCAL_DB_NAME).build();
        localRooms = new LocalRoomStore(database);
        Handler main = new Handler(Looper.getMainLooper());
        repository = new RoomBoardRepository(database.boardDao(), database::runInTransaction,
                new CanonicalUpdateHasher(), main::post);
    }

    LocalRoomStore localRooms() {
        return localRooms;
    }

    BoardRepository repository() {
        return repository;
    }
}
