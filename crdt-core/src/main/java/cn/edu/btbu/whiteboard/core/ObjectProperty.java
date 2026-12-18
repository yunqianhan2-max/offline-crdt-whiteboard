package cn.edu.btbu.whiteboard.core;

import java.util.Objects;

/** 可独立合并的对象属性，每个键固定对应一种不可变值类型。 */
public final class ObjectProperty<T> {
    public static final ObjectProperty<Position> POSITION = new ObjectProperty<>(Position.class);
    public static final ObjectProperty<Size> SIZE = new ObjectProperty<>(Size.class);
    public static final ObjectProperty<Float> ROTATION = new ObjectProperty<>(Float.class);
    public static final ObjectProperty<Integer> Z_ORDER = new ObjectProperty<>(Integer.class);
    public static final ObjectProperty<Integer> COLOR = new ObjectProperty<>(Integer.class);
    public static final ObjectProperty<String> TEXT = new ObjectProperty<>(String.class);
    public static final ObjectProperty<Boolean> LOCKED = new ObjectProperty<>(Boolean.class);
    public static final ObjectProperty<Boolean> VISIBLE = new ObjectProperty<>(Boolean.class);
    public static final ObjectProperty<Float> FONT_SIZE = new ObjectProperty<>(Float.class);
    public static final ObjectProperty<String> PATH = new ObjectProperty<>(String.class);
    public static final ObjectProperty<Float> LINE_WIDTH = new ObjectProperty<>(Float.class);
    public static final ObjectProperty<Integer> TEXT_COLOR = new ObjectProperty<>(Integer.class);

    public static final float WORLD_LIMIT = 1_000_000f;

    private final Class<T> valueType;

    private ObjectProperty(Class<T> valueType) {
        this.valueType = valueType;
    }

    T read(Object value) {
        return valueType.cast(value);
    }

    LwwRegister<T> register(VersionStamp version, Object value) {
        if (!valueType.isInstance(value)) {
            throw new IllegalArgumentException("Invalid value for object property");
        }
        if (this == ROTATION && !Float.isFinite((Float) value)) {
            throw new IllegalArgumentException("Rotation must be finite");
        }
        if (this == FONT_SIZE || this == LINE_WIDTH) {
            float number = (Float) value;
            if (!Float.isFinite(number) || number <= 0f || number > WORLD_LIMIT) {
                throw new IllegalArgumentException("Invalid object style dimension");
            }
        }
        return new LwwRegister<>(version, read(value));
    }

    private static float coordinate(float value) {
        if (!Float.isFinite(value) || Math.abs(value) > WORLD_LIMIT) {
            throw new IllegalArgumentException("Coordinate must be within the world bounds");
        }
        return value == 0f ? 0f : value;
    }

    /** 一对坐标共用一个版本，保持一次拖动的完整位置。 */
    public static final class Position {
        private final float x;
        private final float y;

        public Position(float x, float y) {
            this.x = coordinate(x);
            this.y = coordinate(y);
        }

        public float getX() {
            return x;
        }

        public float getY() {
            return y;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Position)) {
                return false;
            }
            Position position = (Position) other;
            return x == position.x && y == position.y;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y);
        }
    }

    /** 宽高共用一个版本，保持一次缩放的完整尺寸。 */
    public static final class Size {
        private final float width;
        private final float height;

        public Size(float width, float height) {
            if (width <= 0f || height <= 0f) {
                throw new IllegalArgumentException("Dimensions must be positive");
            }
            this.width = coordinate(width);
            this.height = coordinate(height);
        }

        public float getWidth() {
            return width;
        }

        public float getHeight() {
            return height;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Size)) {
                return false;
            }
            Size size = (Size) other;
            return width == size.width && height == size.height;
        }

        @Override
        public int hashCode() {
            return Objects.hash(width, height);
        }
    }
}
