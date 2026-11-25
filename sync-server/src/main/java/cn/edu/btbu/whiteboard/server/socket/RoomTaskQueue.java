package cn.edu.btbu.whiteboard.server.socket;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 同一房间的任务按入队顺序执行。等待前一个任务的房间不占用工作线程。 */
@Component
@Profile("!dev-echo")
public class RoomTaskQueue {
    private final ExecutorService workers = Executors.newFixedThreadPool(
            Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors())));
    private final Map<Long, CompletableFuture<?>> tails = new HashMap<>();

    public synchronized <T> CompletableFuture<T> submit(long roomId, Supplier<T> operation) {
        CompletableFuture<?> previous = tails.get(roomId);
        CompletableFuture<?> ready = previous == null
                ? CompletableFuture.completedFuture(null)
                : previous.handle((result, failure) -> null);
        CompletableFuture<T> current = ready.thenApplyAsync(ignored -> operation.get(), workers);
        tails.put(roomId, current);
        current.whenComplete((result, failure) -> forget(roomId, current));
        // 调用方可以取消等待，但不能提前释放同房间队列的下一项。
        return current.copy();
    }

    private synchronized void forget(long roomId, CompletableFuture<?> completed) {
        tails.remove(roomId, completed);
    }

    @PreDestroy
    void shutdown() {
        workers.shutdown();
    }
}
