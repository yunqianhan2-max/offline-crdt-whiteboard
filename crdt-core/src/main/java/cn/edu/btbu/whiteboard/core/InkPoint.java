package cn.edu.btbu.whiteboard.core;

/** 一个逻辑画布上的采样点，左上角为 (0, 0)，右下角为 (1000, 1000)。 */
public final class InkPoint {
    public static final int CANVAS_SIZE = 1000;

    private final int x;
    private final int y;

    public InkPoint(int x, int y) {
        if (x < 0 || x > CANVAS_SIZE || y < 0 || y > CANVAS_SIZE) {
            throw new IllegalArgumentException("Point coordinates must be in [0, 1000]");
        }
        this.x = x;
        this.y = y;
    }

    public int getX() {
        return x;
    }

    public int getY() {
        return y;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof InkPoint)) {
            return false;
        }
        InkPoint point = (InkPoint) other;
        return x == point.x && y == point.y;
    }

    @Override
    public int hashCode() {
        return 31 * x + y;
    }
}
