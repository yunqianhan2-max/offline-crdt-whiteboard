package cn.edu.btbu.whiteboard.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 抬笔时定稿的一整笔。点的顺序、颜色和笔宽都是笔迹身份校验的一部分。 */
public final class InkStroke {
    private final String strokeId;
    private final String deviceId;
    private final long orderCounter;
    private final int colorArgb;
    private final float width;
    private final List<InkPoint> points;

    public InkStroke(String strokeId, String deviceId, long orderCounter, int colorArgb,
                     float width, List<InkPoint> points) {
        this.strokeId = BoardIds.uuid(strokeId, "strokeId");
        this.deviceId = BoardIds.uuid(deviceId, "deviceId");
        if (orderCounter <= 0) {
            throw new IllegalArgumentException("orderCounter must be positive");
        }
        if (!(width > 0) || Float.isInfinite(width)) {
            throw new IllegalArgumentException("width must be positive and finite");
        }
        if (points == null || points.isEmpty()) {
            throw new IllegalArgumentException("A stroke must have at least one point");
        }
        List<InkPoint> orderedPoints = new ArrayList<>(points);
        if (orderedPoints.contains(null)) {
            throw new IllegalArgumentException("A stroke cannot contain a null point");
        }
        this.orderCounter = orderCounter;
        this.colorArgb = colorArgb;
        this.width = width;
        this.points = Collections.unmodifiableList(orderedPoints);
    }

    public String getStrokeId() {
        return strokeId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public long getOrderCounter() {
        return orderCounter;
    }

    public int getColorArgb() {
        return colorArgb;
    }

    public float getWidth() {
        return width;
    }

    public List<InkPoint> getPoints() {
        return points;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof InkStroke)) {
            return false;
        }
        InkStroke stroke = (InkStroke) other;
        return strokeId.equals(stroke.strokeId)
                && deviceId.equals(stroke.deviceId)
                && orderCounter == stroke.orderCounter
                && colorArgb == stroke.colorArgb
                && Float.compare(width, stroke.width) == 0
                && points.equals(stroke.points);
    }

    @Override
    public int hashCode() {
        return Objects.hash(strokeId, deviceId, orderCounter, colorArgb, width, points);
    }
}
