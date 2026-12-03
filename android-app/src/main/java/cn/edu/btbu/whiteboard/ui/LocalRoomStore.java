package cn.edu.btbu.whiteboard.ui;

import androidx.annotation.WorkerThread;

import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;

final class LocalRoomStore {
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 6;
    private static final Pattern ROOM_CODE = Pattern.compile("[2-9A-HJ-NP-Z]{6}");

    private final BoardDatabase database;
    private final Random random = new Random();

    LocalRoomStore(BoardDatabase database) {
        this.database = database;
    }

    androidx.lifecycle.LiveData<java.util.List<RoomEntity>> observeRooms() {
        return database.boardDao().observeOfflineOpenableRooms();
    }

    BoardDatabase database() {
        return database;
    }

    @WorkerThread
    RoomEntity create() {
        return database.runInTransaction(() -> {
            String code;
            String id;
            do {
                StringBuilder candidate = new StringBuilder(CODE_LENGTH);
                for (int i = 0; i < CODE_LENGTH; i++) {
                    candidate.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
                }
                code = candidate.toString();
                id = roomId(code);
            } while (database.boardDao().findRoom(id) != null);

            // 新建的本机房间从空白画布开始，创建完成后即可离线编辑。
            RoomEntity room = new RoomEntity(id, code, true, System.currentTimeMillis());
            database.boardDao().upsertRoom(room);
            return room;
        });
    }

    @WorkerThread
    RoomEntity findOpenable(String input) {
        String code = input.trim().toUpperCase(Locale.ROOT);
        if (!ROOM_CODE.matcher(code).matches()) {
            return null;
        }
        RoomEntity room = database.boardDao().findRoom(roomId(code));
        return room != null && room.isOpenableOffline() ? room : null;
    }

    private static String roomId(String code) {
        return "local:" + code;
    }
}
