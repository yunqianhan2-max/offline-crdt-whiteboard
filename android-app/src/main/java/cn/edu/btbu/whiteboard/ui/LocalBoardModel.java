package cn.edu.btbu.whiteboard.ui;

import androidx.lifecycle.ViewModel;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.MergeEngine;

/** 独立的本机会话，旋转屏幕时保留；其中的操作不会进入协作房间的待发队列。 */
public final class LocalBoardModel extends ViewModel {
    private static final String ROOM = "local-session";

    private final String replicaId = UUID.randomUUID().toString();
    private BoardState state = BoardState.empty(ROOM);

    List<InkStroke> visibleStrokes() {
        return state.getVisibleStrokes();
    }

    void addStroke(List<InkPoint> points, int color, float width) {
        InkStroke stroke = new InkStroke(UUID.randomUUID().toString(), replicaId,
                state.nextCounter(0), color, width, points);
        state = MergeEngine.apply(state, InkDelta.add(ROOM, stroke));
    }

    void undoLastStroke() {
        List<InkStroke> visible = visibleStrokes();
        if (visible.isEmpty()) {
            return;
        }
        String lastId = visible.get(visible.size() - 1).getStrokeId();
        state = MergeEngine.apply(state, InkDelta.erase(ROOM, replicaId,
                state.nextCounter(0), Collections.singleton(lastId)));
    }
}
