package cn.edu.btbu.whiteboard.server.socket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

class RoomTaskQueueTest {
    @Test
    void serializesOneRoomWhileAnotherRoomCanFinish() throws Exception {
        RoomTaskQueue queue = new RoomTaskQueue();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            var join = queue.submit(1, blockedTask(started, release));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            var update = queue.submit(1, () -> "update");
            assertThat(queue.submit(2, () -> "other room").get(5, TimeUnit.SECONDS)).isEqualTo("other room");
            assertThat(update).isNotDone();
            join.cancel(false);
            assertThat(update).isNotDone();
            release.countDown();
            assertThat(update.get(5, TimeUnit.SECONDS)).isEqualTo("update");
        } finally {
            release.countDown();
            queue.shutdown();
        }
    }

    @Test
    void aFailureDoesNotBlockTheNextOperation() throws Exception {
        RoomTaskQueue queue = new RoomTaskQueue();
        try {
            var failed = queue.submit(1, () -> {
                throw new IllegalStateException("invalid operation");
            });
            var next = queue.submit(1, () -> "next");
            assertThatThrownBy(() -> failed.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(next.get(5, TimeUnit.SECONDS)).isEqualTo("next");
        } finally {
            queue.shutdown();
        }
    }

    private static Supplier<String> blockedTask(CountDownLatch started, CountDownLatch release) {
        return () -> {
            started.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting for the test to release the task");
                }
                return "join";
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
            }
        };
    }
}
