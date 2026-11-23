package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 画布可直接绘制的一帧快照（UI 侧只读）。
 *
 * <p>内容 = <b>已确认可见笔迹 + 待发 ADD 笔迹</b>，再剔除掉“已确认墓碑 ∪ 待发 ERASE”命中的编号，
 * 并按 {@link Stroke#drawingOrder()} 排好序。也就是说：</p>
 *
 * <pre>
 * 正常画面 = 已确认状态(S \ D) + 待发操作叠加
 * </pre>
 *
 * <p>UI 不要再自己做集合运算，直接按 {@link #visibleStrokes()} 顺序遍历绘制。</p>
 *
 * <p>{@link #revision()} 单调递增：值没变就不必重绘，值变了用 DiffUtil 比较列表即可。</p>
 */
public final class BoardSnapshot {

    /** 房间刚打开、还没有任何数据时的空帧。 */
    public static final BoardSnapshot EMPTY =
            new BoardSnapshot(null, 0L, false, Collections.emptyList());

    private final String roomId;
    private final long revision;
    private final boolean initialized;
    private final List<Stroke> visibleStrokes;

    public BoardSnapshot(String roomId, long revision, boolean initialized, List<Stroke> visibleStrokes) {
        this.roomId = roomId;
        this.revision = revision;
        this.initialized = initialized;
        this.visibleStrokes = Collections.unmodifiableList(new ArrayList<>(
                visibleStrokes == null ? Collections.emptyList() : visibleStrokes));
    }

    public String roomId() {
        return roomId;
    }

    public long revision() {
        return revision;
    }

    public boolean initialized() {
        return initialized;
    }

    /** 已排好绘制顺序（counter → deviceId → strokeId 升序）的可绘制笔迹。 */
    public List<Stroke> visibleStrokes() {
        return visibleStrokes;
    }

    public int strokeCount() {
        return visibleStrokes.size();
    }
}
