package cn.edu.btbu.whiteboard.ui;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.Collections;
import java.util.List;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

public final class LocalBoardModel extends ViewModel {
    private BoardRepository repository;
    private String roomId;
    private int pendingSubmissions;
    private final MutableLiveData<Boolean> submitting = new MutableLiveData<>(false);
    private final MutableLiveData<SubmitResult> submission = new MutableLiveData<>();

    void bind(BoardRepository repository, String roomId) {
        if (this.repository == null) {
            this.repository = repository;
            this.roomId = roomId;
            repository.openRoom(roomId);
        }
    }

    LiveData<BoardSnapshot> observeBoard() {
        return repository.observeBoard(roomId);
    }

    LiveData<SubmitResult> observeSubmission() {
        return submission;
    }

    LiveData<Boolean> observeSubmitting() {
        return submitting;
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

    private void beginSubmission() {
        if (pendingSubmissions++ == 0) {
            submitting.setValue(true);
        }
    }

    private void finishSubmission(SubmitResult result) {
        submission.setValue(result);
        if (--pendingSubmissions == 0) {
            submitting.setValue(false);
        }
    }

    @Override
    protected void onCleared() {
        if (repository != null) {
            repository.closeRoom();
        }
    }
}
