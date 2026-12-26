package cn.edu.btbu.whiteboard.ui;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.FreeBoardEntity;

public final class FreeBoardModel extends AndroidViewModel {
    final MutableLiveData<Boolean> busy = new MutableLiveData<>(false);
    final MutableLiveData<ObjectBoardState> state = new MutableLiveData<>();
    final MutableLiveData<String> error = new MutableLiveData<>();
    final MutableLiveData<String> title = new MutableLiveData<>();
    private final BoardDatabase db;
    private final FreeBoardRepository repository;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Deque<Change> undo = new ArrayDeque<>();
    private final Deque<Change> redo = new ArrayDeque<>();
    private String id;
    private java.util.concurrent.Callable<Runnable> failedWork;

    void retry() {
        if (failedWork != null) run(failedWork);
    }

    public FreeBoardModel(@NonNull Application app) {
        super(app);
        db = WhiteboardApp.from(app).database();
        repository = new FreeBoardRepository(db);
    }

    void open(String boardId) {
        id = boardId;
        if (state.getValue() != null || Boolean.TRUE.equals(busy.getValue())) return;
        run(() -> {
            FreeBoardEntity board = db.freeBoardDao().find(boardId);
            if (board == null) throw new IllegalStateException("Board is gone");
            ObjectBoardState loaded = repository.load(boardId);
            db.freeBoardDao().touch(boardId, System.currentTimeMillis());
            return () -> {
                title.setValue(board.title);
                state.setValue(loaded);
            };
        });
    }

    void rename(String value) {
        if (state.getValue() == null) return;
        run(() -> {
            repository.rename(id, value);
            return () -> title.setValue(value);
        });
    }

    void edit(Edit edit) {
        if (state.getValue() == null || Boolean.TRUE.equals(busy.getValue())) return;
        Change change;
        if (edit.type != null) {
            change = new Change(visibility(edit.id, false), visibility(edit.id, true));
        } else {
            BoardObject before = state.getValue().getObjects().get(edit.id);
            if (before == null) return;
            Map<ObjectProperty<?>, Object> previous = new HashMap<>();
            for (ObjectProperty<?> property : edit.values.keySet()) {
                Object value = before.get(property);
                if (value != null) previous.put(property, value);
            }
            if (previous.size() != edit.values.size() || previous.equals(edit.values)) return;
            change = new Change(new Edit(edit.id, null, previous), edit);
        }
        save(edit, () -> {
            undo.push(change);
            if (undo.size() > 100) undo.removeLast();
            redo.clear();
        });
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    void undo() {
        Change change = undo.peek();
        if (change != null) save(change.inverse, () -> redo.push(undo.pop()));
    }

    void redo() {
        Change change = redo.peek();
        if (change != null) save(change.forward, () -> undo.push(redo.pop()));
    }

    static Edit visibility(String id, boolean visible) {
        return new Edit(id, null, Collections.singletonMap(ObjectProperty.VISIBLE, visible));
    }

    private void save(Edit edit, Runnable committed) {
        ObjectBoardState base = state.getValue();
        if (base == null) return;
        run(() -> {
            ObjectBoardState next = repository.save(base, Collections.singletonList(edit));
            return () -> {
                committed.run();
                state.setValue(next);
            };
        });
    }

    private void run(java.util.concurrent.Callable<Runnable> work) {
        if (Boolean.TRUE.equals(busy.getValue())) return;
        failedWork = null;
        busy.setValue(true);
        error.setValue(null);
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            try {
                Runnable apply = work.call();
                main.post(() -> {
                    apply.run();
                    busy.setValue(false);
                });
            } catch (Exception exception) {
                Log.w("FreeBoardModel", "Board operation failed", exception);
                main.post(() -> {
                    failedWork = work;
                    error.setValue(getApplication().getString(state.getValue() == null
                            ? R.string.free_open_failed : R.string.free_save_failed));
                    busy.setValue(false);
                });
            }
        });
    }

    private static final class Change {
        final Edit inverse, forward;

        Change(Edit inverse, Edit forward) {
            this.inverse = inverse;
            this.forward = forward;
        }
    }
}
