package cn.edu.btbu.whiteboard.ui;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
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
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;
import cn.edu.btbu.whiteboard.sync.SyncClient;

public final class LocalBoardModel extends ViewModel {
    private BoardRepository repository;
    private final MutableLiveData<BoardSnapshot> boardSnapshots = new MutableLiveData<>();
    private final MutableLiveData<RoomUiState> roomState = new MutableLiveData<>();
    private final Observer<BoardSnapshot> boardObserver = boardSnapshots::setValue;
    private final Observer<RoomUiState> roomObserver = roomState::setValue;
    private SyncClient syncClient;
    private Supplier<SyncClient> syncClientFactory;
    private Function<SyncClient, Runnable> networkMonitoringFactory;
    private Runnable detachNetworkMonitoring;
    private java.util.function.Consumer<String> roomNotice;

    void onRoomNotice(java.util.function.Consumer<String> listener) {
        roomNotice = listener;
    }
    private String roomId;
    private int pendingSubmissions;
    private boolean eraseInProgress;
    private boolean cleared;
    private final java.util.Deque<PendingStroke> redoInk = new java.util.ArrayDeque<>();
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
            selectPage(roomId);
        }
    }

    void selectPage(String pageId) {
        if (pageId.equals(roomId)) return;
        closePage();
        roomId = pageId;
        redoInk.clear();
        boardSnapshots.setValue(BoardSnapshot.EMPTY);
        submission.setValue(null);
        if (syncClientFactory == null) {
            repository.openRoom(roomId);
        } else {
            roomState.setValue(new RoomUiState(roomId, ConnectionState.CONNECTING, false, 0, 0, 0, 0, null));
            syncClient = syncClientFactory.get();
            syncClient.onRoomNotice(type -> {
                if (roomNotice != null) roomNotice.accept(type);
            });
            syncClient.open(roomId);
            if (networkMonitoringFactory != null) {
                detachNetworkMonitoring = networkMonitoringFactory.apply(syncClient);
            }
            repository.observeRoom(roomId).observeForever(roomObserver);
        }
        repository.observeBoard(roomId).observeForever(boardObserver);
    }

    private void closePage() {
        if (roomId == null) return;
        repository.observeBoard(roomId).removeObserver(boardObserver);
        if (syncClient != null) {
            repository.observeRoom(roomId).removeObserver(roomObserver);
            if (detachNetworkMonitoring != null) {
                detachNetworkMonitoring.run();
                detachNetworkMonitoring = null;
            }
            syncClient.close();
            syncClient = null;
        }
        repository.closeRoom(roomId);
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

    void addStroke(PendingStroke stroke, Runnable onSavedOrFailed) {
        beginSubmission();
        saveStroke(stroke, onSavedOrFailed, true);
    }

    void retryFailedStrokes() {
        List<PendingStroke> drafts = failedStrokeDrafts();
        if (pendingSubmissions != 0 || drafts.isEmpty()) {
            return;
        }
        for (PendingStroke stroke : drafts) {
            beginSubmission();
            saveStroke(stroke, null, true);
        }
    }

    void discardFailedStrokes() {
        if (pendingSubmissions == 0) {
            failedStrokes.setValue(Collections.emptyList());
            submission.setValue(null);
        }
    }

    private void saveStroke(PendingStroke stroke, Runnable onSavedOrFailed, boolean newEdit) {
        repository.submitStroke(roomId, stroke, result -> {
            List<PendingStroke> drafts = new ArrayList<>(failedStrokeDrafts());
            if (result.isSavedLocally()) {
                if (newEdit) redoInk.clear();
                if (drafts.remove(stroke)) {
                    failedStrokes.setValue(Collections.unmodifiableList(drafts));
                }
            } else if (!drafts.contains(stroke)) {
                drafts.add(stroke);
                failedStrokes.setValue(Collections.unmodifiableList(drafts));
            }
            finishSubmission(result);
            // The repository posts saved strokes before delivering the result.
            if (onSavedOrFailed != null) {
                onSavedOrFailed.run();
            }
        });
    }

    void undoLastStroke() {
        BoardSnapshot snapshot = observeBoard().getValue();
        if (pendingSubmissions == 0 && snapshot != null && snapshot.initialized()
                && snapshot.lastOwnStrokeId() != null) {
            Stroke previous = null;
            for (Stroke stroke : snapshot.visibleStrokes()) {
                if (stroke.strokeId().equals(snapshot.lastOwnStrokeId())) previous = stroke;
            }
            if (previous == null) return;
            PendingStroke draft = new PendingStroke(previous.color(), previous.width(), previous.points());
            beginSubmission();
            repository.submitErase(snapshot.roomId(), Collections.singleton(snapshot.lastOwnStrokeId()), result -> {
                if (result.isSavedLocally()) redoInk.push(draft);
                finishSubmission(result);
            });
        }
    }

    boolean canRedoInk() { return !redoInk.isEmpty(); }

    void redoStroke() {
        if (pendingSubmissions != 0 || redoInk.isEmpty()) return;
        PendingStroke stroke = redoInk.peek();
        beginSubmission();
        repository.submitStroke(roomId, stroke, result -> {
            if (result.isSavedLocally()) redoInk.pop();
            finishSubmission(result);
        });
    }

    void reconnect() { if (syncClient != null) syncClient.reconnectNow(); }

    void eraseStrokes(List<StrokePoint> trail, float radius) {
        BoardSnapshot snapshot = boardSnapshots.getValue();
        if (pendingSubmissions != 0 || snapshot == null || !snapshot.initialized()
                || snapshot.strokeCount() == 0 || trail.isEmpty()) {
            return;
        }
        eraseInProgress = true;
        beginSubmission();
        eraseWorker.execute(() -> {
            Set<String> hits = StrokeHitTest.hitIds(
                    snapshot.visibleStrokes(), trail, radius);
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
            if (result.isSavedLocally()) redoInk.clear();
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
        closePage();
    }
}
