package cn.edu.btbu.whiteboard.data;

import cn.edu.btbu.whiteboard.data.model.BoardUpdate;

/** 为持久化的待发操作计算规范载荷摘要。 */
@FunctionalInterface
public interface PayloadHashFunction {

    /** 返回规范载荷的 SHA-256 十六进制小写字符串。 */
    String hash(BoardUpdate update);
}
