package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;
import cn.edu.btbu.whiteboard.sync.SyncClient;

public final class LocalBoardModel extends ViewModel {
    private BoardRepository repository;
    private LiveData<BoardSnapshot> boardSnapshots;
    private LiveData<RoomUiState> roomState;
    private SyncClient syncClient;
    private String roomId;
    private int pendingSubmissions;
    private boolean eraseInProgress;
    private boolean cleared;
    private final ExecutorService eraseWorker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final MutableLiveData<Boolean> submitting = new MutableLiveData<>(false);
    private final MutableLiveData<SubmitResult> submission = new MutableLiveData<>();

    void bind(BoardRepository repository, String roomId, Supplier<SyncClient> syncClientFactory) {
        if (this.repository == null) {
            this.repository = repository;
            this.roomId = roomId;
            if (syncClientFactory == null) {
                repository.openRoom(roomId);
            } else {
                syncClient = syncClientFactory.get();
                syncClient.open(roomId);
                roomState = repository.observeRoom(roomId);
            }
            boardSnapshots = repository.observeBoard(roomId);
        }
    }

    LiveData<BoardSnapshot> observeBoard() {
        return boardSnapshots;
    }

    LiveData<RoomUiState> observeRoomState() {
        return roomState;
    }

    LiveData<SubmitResult> observeSubmission() {
        return submission;
    }

    LiveData<Boolean> observeSubmitting() {
        return submitting;
    }

    boolean isEraseInProgress() {
        return eraseInProgress;
    }

    void addStroke(PendingStroke stroke) {
        beginSubmission();
        repository.submitStroke(roomId, stroke, this::finishSubmission);
    }

    void undoLastStroke() {
        BoardSnapshot snapshot = observeBoard().getValue();
        if (pendingSubmissions == 0 && snapshot != null && snapshot.strokeCount() > 0) {
            List<Stroke> visible = snapshot.visibleStrokes();
            String lastId = visible.get(visible.size() - 1).strokeId();
            beginSubmission();
            repository.submitErase(roomId, Collections.singleton(lastId), this::finishSubmission);
        }
    }

    void eraseStrokes(List<StrokePoint> trail) {
        BoardSnapshot snapshot = boardSnapshots.getValue();
        if (pendingSubmissions != 0 || snapshot == null || !snapshot.initialized()
                || snapshot.strokeCount() == 0 || trail.isEmpty()) {
            return;
        }
        eraseInProgress = true;
        beginSubmission();
        eraseWorker.execute(() -> {
            Set<String> hits = StrokeHitTest.hitIds(
                    snapshot.visibleStrokes(), trail, LocalInkView.ERASER_RADIUS);
            mainHandler.post(() -> submitEraseHits(hits));
        });
    }

    private void submitEraseHits(Set<String> hits) {
        if (cleared) {
            return;
        }
        if (hits.isEmpty()) {
            eraseInProgress = false;
            endSubmission();
            return;
        }
        repository.submitErase(roomId, hits, result -> {
            eraseInProgress = false;
            finishSubmission(result);
        });
    }

    private void beginSubmission() {
        if (pendingSubmissions++ == 0) {
            submitting.setValue(true);
        }
    }

    private void finishSubmission(SubmitResult result) {
        submission.setValue(result);
        endSubmission();
    }

    private void endSubmission() {
        if (--pendingSubmissions == 0) {
            submitting.setValue(false);
        }
    }

    @Override
    protected void onCleared() {
        cleared = true;
        eraseWorker.shutdownNow();
        if (syncClient != null) {
            syncClient.close();
        }
        if (repository != null) {
            repository.closeRoom();
        }
    }
}
