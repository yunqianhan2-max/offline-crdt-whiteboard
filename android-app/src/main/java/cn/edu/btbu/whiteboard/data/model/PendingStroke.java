package cn.edu.btbu.whiteboard.data.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * UI 抬笔后交给 {@code BoardRepository} 的一笔“待定笔迹”。
 *
 * <p>这里只有<b>内容</b>（颜色、笔宽、点序列），没有 {@code strokeId} / {@code opId} / {@code counter}：
 * 那三样必须在“分配计数 + 写 Outbox”的同一个事务里由仓库产生（方案 p7），
 * UI 提前生成会撞号。</p>
 *
 * <p>不可变：构造后内容不再变化，重发只发原件。</p>
 */
public final class PendingStroke {

    private final int color;
    private final float width;
    private final List<StrokePoint> points;

    public PendingStroke(int color, float width, List<StrokePoint> points) {
        if (width <= 0f || !Float.isFinite(width)) {
            throw new IllegalArgumentException("笔宽必须大于 0: " + width);
        }
        if (points == null || points.isEmpty()) {
            throw new IllegalArgumentException("待提交的笔迹至少要有一个点");
        }
        this.color = color;
        this.width = width;
        this.points = Collections.unmodifiableList(new ArrayList<>(points));
    }

    /** 单点笔迹（点一下），用于最小链路联调。 */
    public static PendingStroke dotOf(float x, float y) {
        return new PendingStroke(
                Stroke.DEFAULT_COLOR,
                Stroke.DEFAULT_WIDTH,
                Collections.singletonList(new StrokePoint(x, y)));
    }

    public int color() {
        return color;
    }

    public float width() {
        return width;
    }

    public List<StrokePoint> points() {
        return points;
    }
}
