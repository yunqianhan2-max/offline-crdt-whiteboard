package cn.edu.btbu.whiteboard.ui;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.memory.InMemoryBoardRepository;
import cn.edu.btbu.whiteboard.data.memory.PreviewPayloadHasher;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;

/** 本机试写用的内存房间，生命周期与 App 进程一致。 */
public final class PreviewRooms extends Application {
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 6;

    private final Random random = new Random();
    private final Map<String, String> roomIds = new HashMap<>();
    private BoardRepository repository;

    @Override
    public void onCreate() {
        super.onCreate();
        Handler main = new Handler(Looper.getMainLooper());
        repository = new InMemoryBoardRepository(
                UUID.randomUUID().toString(), new PreviewPayloadHasher(), main::post);
    }

    String createRoom() {
        String code;
        do {
            StringBuilder candidate = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) {
                candidate.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            }
            code = candidate.toString();
        } while (roomIds.containsKey(code));

        String roomId = UUID.randomUUID().toString();
        repository.applySnapshot(new RoomSnapshot(roomId, 1, Collections.emptyList(),
                Collections.emptySet(), 0, 0));
        roomIds.put(code, roomId);
        return code;
    }

    String findRoomId(String code) {
        return roomIds.get(code.trim().toUpperCase(Locale.ROOT));
    }

    BoardRepository repository() {
        return repository;
    }
}
