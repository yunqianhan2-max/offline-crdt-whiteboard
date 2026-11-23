package cn.edu.btbu.whiteboard.data.model;

/**
 * 画布上的一个采样点。
 *
 * <p>坐标属于 1000×1000 逻辑画布（方案 p5 的 Matrix 等比映射已由 UI 完成），
 * 不是屏幕像素；data 层不做任何缩放换算。</p>
 */
public final class StrokePoint {

    private final float x;
    private final float y;
    private final float pressure;

    public StrokePoint(float x, float y, float pressure) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(pressure)) {
            throw new IllegalArgumentException(
                    "坐标与压感必须是有限数值: x=" + x + ", y=" + y + ", pressure=" + pressure);
        }
        this.x = x;
        this.y = y;
        this.pressure = pressure;
    }

    /** 无压感采样（多数设备 ACTION_MOVE 只给坐标）。 */
    public StrokePoint(float x, float y) {
        this(x, y, 1.0f);
    }

    public float x() {
        return x;
    }

    public float y() {
        return y;
    }

    public float pressure() {
        return pressure;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof StrokePoint)) {
            return false;
        }
        StrokePoint that = (StrokePoint) o;
        return Float.compare(that.x, x) == 0
                && Float.compare(that.y, y) == 0
                && Float.compare(that.pressure, pressure) == 0;
    }

    @Override
    public int hashCode() {
        int result = Float.hashCode(x);
        result = 31 * result + Float.hashCode(y);
        result = 31 * result + Float.hashCode(pressure);
        return result;
    }

    @Override
    public String toString() {
        return "StrokePoint{x=" + x + ", y=" + y + ", pressure=" + pressure + '}';
    }
}
