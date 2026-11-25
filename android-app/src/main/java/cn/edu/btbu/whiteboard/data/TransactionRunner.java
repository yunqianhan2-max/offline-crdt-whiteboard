package cn.edu.btbu.whiteboard.data;

/**
 * 事务边界抽象。
 *
 * <p>正式实现包一层 {@code RoomDatabase.runInTransaction}，保证“分配计数 + 写 Outbox”、
 * “合入已确认 + 清待发”、“移出待发 + 写草稿”各自原子（方案 p7）。
 * 抽成接口是为了让仓库逻辑能在纯 JVM 测试里用假 DAO 跑，不必起 instrumentation。</p>
 */
@FunctionalInterface
public interface TransactionRunner {

    /** 在一个事务内执行 {@code work}；抛异常时整体回滚。 */
    void run(Runnable work);
}
