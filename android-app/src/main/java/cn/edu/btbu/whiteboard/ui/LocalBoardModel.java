package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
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
    private Supplier<SyncClient> syncClientFactory;
    private Function<SyncClient, Runnable> networkMonitoringFactory;
    private Runnable detachNetworkMonitoring;
    private String roomId;
    private int pendingSubmissions;
    private boolean eraseInProgress;
    private boolean cleared;
    private final ExecutorService eraseWorker = Executors.newSingleThreadExecutor();
    private final Executor mainExecutor;
    private final MutableLiveData<Boolean> submitting = new MutableLiveData<>(false);
    private final MutableLiveData<SubmitResult> submission = new MutableLiveData<>();
    private final MutableLiveData<List<PendingStroke>> failedStrokes =
            new MutableLiveData<>(Collections.emptyList());

    public LocalBoardModel() {
        this(new Handler(Looper.getMainLooper())::post);
    }

    LocalBoardModel(Executor mainExecutor) {
        this.mainExecutor = mainExecutor;
    }

    void bind(BoardRepository repository, String roomId, Supplier<SyncClient> syncClientFactory,
              Function<SyncClient, Runnable> networkMonitoringFactory) {
        if (this.repository == null) {
            this.repository = repository;
            this.syncClientFactory = syncClientFactory;
            this.networkMonitoringFactory = networkMonitoringFactory;
            openPage(roomId);
        }
    }

    String pageId() {
        return roomId;
    }

    boolean openPage(String pageId) {
        if (pageId.equals(roomId)) {
            return true;
        }
        if (pendingSubmissions != 0 || !failedStrokeDrafts().isEmpty()) {
            return false;
        }
        closeSyncClient();
        roomId = pageId;
        if (syncClientFactory == null) {
            repository.openRoom(pageId);
        } else {
            syncClient = syncClientFactory.get();
            syncClient.open(pageId);
            detachNetworkMonitoring = networkMonitoringFactory.apply(syncClient);
            roomState = repository.observeRoom(pageId);
        }
        boardSnapshots = repository.observeBoard(pageId);
        submission.setValue(null);
        return true;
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

    LiveData<List<PendingStroke>> observeFailedStrokes() {
        return failedStrokes;
    }

    @NonNull
    List<PendingStroke> failedStrokeDrafts() {
        List<PendingStroke> drafts = failedStrokes.getValue();
        return drafts == null ? Collections.emptyList() : drafts;
    }

    LiveData<Boolean> observeSubmitting() {
        return submitting;
    }

    boolean isEraseInProgress() {
        return eraseInProgress;
    }

    void addStroke(PendingStroke stroke) {
        addStroke(stroke, () -> { });
    }

    void addStroke(PendingStroke stroke, Runnable clearPreview) {
        beginSubmission();
        saveStroke(stroke, clearPreview);
    }

    void retryFailedStrokes() {
        List<PendingStroke> drafts = failedStrokeDrafts();
        if (pendingSubmissions != 0 || drafts.isEmpty()) {
            return;
        }
        for (PendingStroke stroke : drafts) {
            beginSubmission();
            saveStroke(stroke, () -> { });
        }
    }

    void discardFailedStrokes() {
        if (pendingSubmissions == 0) {
            failedStrokes.setValue(Collections.emptyList());
            submission.setValue(null);
        }
    }

    private void saveStroke(PendingStroke stroke, Runnable clearPreview) {
        repository.submitStroke(roomId, stroke, result -> {
            List<PendingStroke> drafts = new ArrayList<>(failedStrokeDrafts());
            if (result.isSavedLocally()) {
                if (drafts.remove(stroke)) {
                    failedStrokes.setValue(Collections.unmodifiableList(drafts));
                }
            } else if (!drafts.contains(stroke)) {
                drafts.add(stroke);
                failedStrokes.setValue(Collections.unmodifiableList(drafts));
            }
            finishSubmission(result);
            clearPreview.run();
        });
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
            List<Stroke> ink = new ArrayList<>(snapshot.visibleStrokes());
            ink.removeIf(stroke -> stroke.color() == LocalInkView.PIXEL_ERASE);
            Set<String> hits = StrokeHitTest.hitIds(ink, trail, LocalInkView.ERASER_RADIUS);
            mainExecutor.execute(() -> submitEraseHits(hits));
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
        closeSyncClient();
        if (repository != null) {
            repository.closeRoom();
        }
    }

    private void closeSyncClient() {
        if (detachNetworkMonitoring != null) {
            detachNetworkMonitoring.run();
            detachNetworkMonitoring = null;
        }
        if (syncClient != null) {
            syncClient.close();
            syncClient = null;
        }
    }
}
