package cn.edu.btbu.whiteboard.sync;

/**
 * 协议报文不合法时抛出（版本不符、字段缺失、编号格式错、坐标越界、内外层不一致等）。
 *
 * <p>调用方（{@link SyncClient}）捕获后按“丢弃这条消息并记录”处理，
 * 不要让它把整个会话线程打挂。</p>
 */
public final class ProtocolException extends Exception {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
