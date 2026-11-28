package cn.edu.btbu.whiteboard.sync;

/**
 * 延时调度的最小抽象（只用于重连退避与超时看门狗）。
 *
 * <p>抽出来是为了让 {@link SyncClient} 的定时逻辑能在纯 JVM 测试里用「手动时钟」驱动，
 * 不必真的等 1 秒、30 秒。</p>
 */
public interface Scheduler {

    /** 延时执行一次；返回的句柄可取消。 */
    Handle schedule(Runnable task, long delayMillis);

    /** 调度句柄。 */
    interface Handle {

        void cancel();
    }
}
