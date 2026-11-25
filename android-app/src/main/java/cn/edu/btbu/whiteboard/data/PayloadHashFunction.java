package cn.edu.btbu.whiteboard.data;

import cn.edu.btbu.whiteboard.data.model.BoardUpdate;

/**
 * 规范载荷摘要的接缝。
 *
 * <p><b>正式实现必须由 {@code crdt-core} 的 CanonicalCodec 提供</b>：
 * 固定字段顺序、UTF-8、整数表示、集合排序，再算 SHA-256 十六进制。
 * 采用固定顺序，保证同一操作重算时能得到相同的摘要。ACK v1 不传输该摘要。</p>
 *
 * <p>这个接口现在只在内存实现里用临时实现占位；等 {@code crdt-core} 合入后
 * 换成一个薄适配器即可，不需要改 {@link BoardRepository} 的任何方法签名。</p>
 */
@FunctionalInterface
public interface PayloadHashFunction {

    /** 返回规范载荷的 SHA-256 十六进制小写字符串。 */
    String hash(BoardUpdate update);
}
