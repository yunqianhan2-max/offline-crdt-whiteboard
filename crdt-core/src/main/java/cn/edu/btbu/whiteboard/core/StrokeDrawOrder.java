package cn.edu.btbu.whiteboard.core;

import java.util.Comparator;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/** 顺序从画布底层到顶层。标识符已校验为小写 UUID，按字符序比较。 */
public enum StrokeDrawOrder implements Comparator<InkStroke> {
    INSTANCE;

    private static final Comparator<InkStroke> CORE_ORDER =
            forStrokes(InkStroke::getOrderCounter, InkStroke::getDeviceId, InkStroke::getStrokeId);

    /** 手机端可传入自己的笔迹字段，在绘制时沿用核心模型的层级。 */
    public static <T> Comparator<T> forStrokes(ToLongFunction<T> counter,
                                               Function<T, String> deviceId,
                                               Function<T, String> strokeId) {
        return Comparator.comparingLong(counter).thenComparing(deviceId).thenComparing(strokeId);
    }

    @Override
    public int compare(InkStroke left, InkStroke right) {
        return CORE_ORDER.compare(left, right);
    }
}
