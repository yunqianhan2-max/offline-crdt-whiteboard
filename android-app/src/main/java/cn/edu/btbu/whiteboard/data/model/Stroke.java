package cn.edu.btbu.whiteboard.data.model;

import cn.edu.btbu.whiteboard.core.StrokeDrawOrder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 一笔完整笔迹（V2 模型的“整笔”，不可变）。
 *
 * <p>铁律（方案 p4）：<b>没有“改笔迹”这回事</b>。想改颜色或补点就是新的一笔，
 * 旧的一笔要么保留、要么被擦除标记命中。所以本类一旦构造就不再可变，
 * 重发时原样发送，opId 与内容都不许变。</p>
 *
 * <p>{@code strokeId} 是<b>每一笔独立的随机 UUID</b>，与 {@code opId}（{@code deviceId + ":" + counter}）
 * 不同：{@code opId} 标识“这一次操作”，{@code strokeId} 标识“这一笔笔迹”。两者都由
 * {@code BoardRepository} 分配，UI 不自己造（见 {@code docs/fixtures/add-stroke.json}）。</p>
 */
public final class Stroke {

    public static final int DEFAULT_COLOR = 0xFF000000;
    public static final float DEFAULT_WIDTH = 4.0f;
    private static final Comparator<Stroke> DRAW_ORDER =
            StrokeDrawOrder.forStrokes(Stroke::counter, Stroke::deviceId, Stroke::strokeId);

    private final String strokeId;
    private final String deviceId;
    private final long counter;
    private final int color;
    private final float width;
    private final List<StrokePoint> points;

    public Stroke(String strokeId,
                  String deviceId,
                  long counter,
                  int color,
                  float width,
                  List<StrokePoint> points) {
        if (strokeId == null || strokeId.isEmpty()) {
            throw new IllegalArgumentException("strokeId 不能为空");
        }
        if (deviceId == null || deviceId.isEmpty()) {
            throw new IllegalArgumentException("deviceId 不能为空");
        }
        if (counter <= 0L) {
            throw new IllegalArgumentException("counter 必须是正整数: " + counter);
        }
        if (width <= 0f || !Float.isFinite(width)) {
            throw new IllegalArgumentException("笔宽必须大于 0: " + width);
        }
        if (points == null || points.isEmpty()) {
            throw new IllegalArgumentException("笔迹至少要有一个点");
        }
        this.strokeId = strokeId;
        this.deviceId = deviceId;
        this.counter = counter;
        this.color = color;
        this.width = width;
        this.points = Collections.unmodifiableList(new ArrayList<>(points));
    }

    public String strokeId() {
        return strokeId;
    }

    public String deviceId() {
        return deviceId;
    }

    public long counter() {
        return counter;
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

    public int pointCount() {
        return points.size();
    }

    /**
     * 绘制层级：按 {@code counter → deviceId → strokeId} 升序，后画的在上层（方案 p4）。
     * UI 直接按这个顺序遍历绘制即可，不要用手机墙上时间排序。
     */
    public static Comparator<Stroke> drawingOrder() {
        return DRAW_ORDER;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Stroke)) {
            return false;
        }
        Stroke stroke = (Stroke) o;
        return counter == stroke.counter
                && color == stroke.color
                && Float.compare(stroke.width, width) == 0
                && strokeId.equals(stroke.strokeId)
                && deviceId.equals(stroke.deviceId)
                && points.equals(stroke.points);
    }

    @Override
    public int hashCode() {
        return Objects.hash(strokeId, deviceId, counter, color, width, points);
    }

    @Override
    public String toString() {
        return "Stroke{strokeId='" + strokeId + "', deviceId='" + deviceId + "', counter=" + counter
                + ", color=" + Integer.toHexString(color) + ", width=" + width
                + ", points=" + points.size() + '}';
    }
}
