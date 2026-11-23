package cn.edu.btbu.whiteboard.data.model;

/**
 * UPDATE 的两种操作类型（方案 p6）。
 *
 * <p>V2 只有这两种，没有“移动/旋转/改属性”。别把执行手册那版的对象级矩形搬进来。</p>
 */
public enum OpType {

    /** 新增一整笔笔迹，payload 是完整笔迹。 */
    ADD("ADD"),

    /** 擦除一组笔迹编号，payload 是编号集合（一次 ≤ 100 个）。 */
    ERASE("ERASE");

    private final String wireName;

    OpType(String wireName) {
        this.wireName = wireName;
    }

    /** 协议里的字面量，序列化时用它，不要用 {@code name()} 之外的写法。 */
    public String wireName() {
        return wireName;
    }
}
