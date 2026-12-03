package cn.edu.btbu.whiteboard.sync;

/**
 * 同步通道抽象：只负责「连上、发文本、收文本、断开」，不碰协议、不碰 UI。
 *
 * <p>抽出这一层是为了让 {@link SyncClient} 能在纯 JVM 测试里用假通道跑完整流程
 * （真通道 {@link OkHttpSyncTransport} 需要 OkHttp 和真实网络）。</p>
 */
public interface SyncTransport {

    /** 建立连接；回调可能来自任意线程。 */
    void connect(String url, Listener listener);

    /** 发送一条文本消息；返回 {@code false} 表示当前发不出去（队列满、连接已断）。 */
    boolean send(String text);

    /** 主动断开。 */
    void close();

    /** 连接事件回调。 */
    interface Listener {

        void onOpen();

        void onMessage(String text);

        void onFailure(Throwable error, String detail);

        void onClosed(int code, String reason);
    }
}
