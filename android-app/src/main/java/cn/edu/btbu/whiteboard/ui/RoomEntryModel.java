package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.StringRes;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.sync.RoomApi;

public final class RoomEntryModel extends ViewModel {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MutableLiveData<Boolean> loading = new MutableLiveData<>(false);
    private final MutableLiveData<Result> result = new MutableLiveData<>();

    LiveData<Boolean> loading() {
        return loading;
    }

    LiveData<Result> result() {
        return result;
    }

    void consumeResult() {
        result.setValue(null);
    }

    void open(Supplier<RoomEntity> request) {
        if (beginRequest()) {
            loadRoom(request, false);
        }
    }

    LiveData<List<RoomEntity>> observeCachedRooms(BoardDatabase database) {
        return database.boardDao().observeOfflineOpenableRooms();
    }

    void openCached(RoomEntity room) {
        if (room.isOpenableOffline() && beginRequest()) {
            complete(new Result(room, true, 0, null));
        }
    }

    void openOnline(BoardDatabase database, Consumer<RoomApi.RoomCallback> request) {
        if (!beginRequest()) {
            return;
        }
        try {
            request.accept(new RoomApi.RoomCallback() {
                @Override
                public void onSuccess(RoomApi.RoomInfo room) {
                    loadRoom(() -> rememberOnlineRoom(database, room), true);
                }

                @Override
                public void onError(RoomApi.RoomError error) {
                    complete(new Result(null, true, 0, error.message()));
                }
            });
        } catch (IllegalArgumentException exception) {
            complete(new Result(null, true, R.string.invalid_server_address, null));
        }
    }

    private boolean beginRequest() {
        if (Boolean.TRUE.equals(loading.getValue())) {
            return false;
        }
        loading.setValue(true);
        return true;
    }

    private void complete(Result outcome) {
        loading.setValue(false);
        result.setValue(outcome);
    }

    private void loadRoom(Supplier<RoomEntity> request, boolean online) {
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            Result outcome = runRequest(request, online);
            main.post(() -> complete(outcome));
        });
    }

    private Result runRequest(Supplier<RoomEntity> request, boolean online) {
        try {
            RoomEntity room = request.get();
            return new Result(room, online, room == null ? R.string.local_room_not_found : 0, null);
        } catch (RuntimeException exception) {
            Log.w("RoomEntryModel", "Cannot open room", exception);
            return new Result(null, online, R.string.local_room_storage_error, null);
        }
    }

    static RoomEntity rememberOnlineRoom(BoardDatabase database, RoomApi.RoomInfo info) {
        if (!RoomApi.isValidCode(info.roomCode())) {
            throw new IllegalArgumentException("Invalid room code from the server");
        }
        String code = info.roomCode().trim().toUpperCase(Locale.ROOT);
        return database.runInTransaction(() -> {
            RoomEntity cached = database.boardDao().findRoom(info.roomId());
            if (cached != null && cached.roomCode != null && !code.equals(cached.roomCode)) {
                throw new IllegalStateException("Server room code differs from the cached room");
            }
            RoomEntity room = new RoomEntity(info.roomId(), code,
                    cached != null && cached.initialized, System.currentTimeMillis());
            database.boardDao().upsertRoom(room);
            return room;
        });
    }

    static final class Result {
        final RoomEntity room;
        final boolean online;
        @StringRes final int errorMessage;
        final String apiError;

        Result(RoomEntity room, boolean online, @StringRes int errorMessage, String apiError) {
            this.room = room;
            this.online = online;
            this.errorMessage = errorMessage;
            this.apiError = apiError;
        }
    }
}
