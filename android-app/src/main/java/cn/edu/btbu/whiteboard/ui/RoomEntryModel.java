package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.StringRes;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.function.Supplier;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;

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
        if (Boolean.TRUE.equals(loading.getValue())) {
            return;
        }
        loading.setValue(true);
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            Result outcome = runRequest(request);
            main.post(() -> {
                loading.setValue(false);
                result.setValue(outcome);
            });
        });
    }

    private Result runRequest(Supplier<RoomEntity> request) {
        try {
            RoomEntity room = request.get();
            return new Result(room, room == null ? R.string.local_room_not_found : 0);
        } catch (RuntimeException exception) {
            Log.w("RoomEntryModel", "Cannot open local room", exception);
            return new Result(null, R.string.local_room_storage_error);
        }
    }

    static final class Result {
        final RoomEntity room;
        @StringRes final int errorMessage;

        Result(RoomEntity room, @StringRes int errorMessage) {
            this.room = room;
            this.errorMessage = errorMessage;
        }
    }
}
