package cn.edu.btbu.whiteboard.sync;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** 生产实现：单线程调度器。 */
public final class ExecutorScheduler implements Scheduler {

    private final ScheduledExecutorService executor;

    public ExecutorScheduler() {
        this(Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sync-scheduler");
            thread.setDaemon(true);
            return thread;
        }));
    }

    ExecutorScheduler(ScheduledExecutorService executor) {
        this.executor = executor;
    }

    @Override
    public Handle schedule(Runnable task, long delayMillis) {
        final ScheduledFuture<?> future = executor.schedule(task, Math.max(0L, delayMillis),
                TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
