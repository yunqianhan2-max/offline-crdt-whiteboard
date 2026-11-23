package cn.edu.btbu.whiteboard.data;

import cn.edu.btbu.whiteboard.data.model.BoardUpdate;

/**
 * 规范载荷摘要的接缝。
 *
 * <p><b>正式实现必须由 {@code crdt-core} 的 CanonicalCodec 提供</b>：
 * 固定字段顺序、UTF-8、整数表示、集合排序，再算 SHA-256 十六进制。
 * 禁止用 {@code JSONObject.toString()} 之类顺序不稳定的序列化——否则 ACK 的
 * payloadHash 校验会随机失败（方案 §3.5）。</p>
 *
 * <p>这个接口现在只在内存实现里用临时实现占位；等 {@code crdt-core} 合入后
 * 换成一个薄适配器即可，不需要改 {@link BoardRepository} 的任何方法签名。</p>
 */
@FunctionalInterface
public interface PayloadHashFunction {

    /** 返回规范载荷的 SHA-256 十六进制小写字符串。 */
    String hash(BoardUpdate update);
}
