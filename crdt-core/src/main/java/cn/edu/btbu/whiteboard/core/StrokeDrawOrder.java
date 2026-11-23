package cn.edu.btbu.whiteboard.core;

import java.util.Comparator;

/** 顺序从画布底层到顶层。标识符已校验为小写 UUID，按字符序比较。 */
public enum StrokeDrawOrder implements Comparator<InkStroke> {
    INSTANCE;

    @Override
    public int compare(InkStroke left, InkStroke right) {
        int counterOrder = Long.compare(left.getOrderCounter(), right.getOrderCounter());
        if (counterOrder != 0) {
            return counterOrder;
        }
        int deviceOrder = left.getDeviceId().compareTo(right.getDeviceId());
        if (deviceOrder != 0) {
            return deviceOrder;
        }
        return left.getStrokeId().compareTo(right.getStrokeId());
    }
}
