package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import cn.edu.btbu.whiteboard.data.memory.InMemoryBoardRepository;
import cn.edu.btbu.whiteboard.data.memory.PreviewPayloadHasher;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;

public class LocalBoardModelRetryTest {
    private static final String ROOM = "retry-room";
    private final AtomicBoolean failNextSave = new AtomicBoolean();
    private final BlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    private InMemoryBoardRepository repository;
    private LocalBoardModel board;

    @Before
    public void setUp() {
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override
            public void executeOnDiskIO(Runnable runnable) {
                runnable.run();
            }

            @Override
            public void postToMainThread(Runnable runnable) {
                runnable.run();
            }

            @Override
            public boolean isMainThread() {
                return true;
            }
        });
        PreviewPayloadHasher hasher = new PreviewPayloadHasher();
        repository = new InMemoryBoardRepository("retry-device", update -> {
            if (failNextSave.getAndSet(false)) {
                throw new IllegalStateException("Injected local save failure");
            }
            return hasher.hash(update);
        }, callbacks::add);
        repository.applySnapshot(new RoomSnapshot(
                ROOM, 1, Collections.emptyList(), Collections.emptySet(), 0, 0));
        board = new LocalBoardModel(Runnable::run);
        board.bind(repository, ROOM, null, null);
    }

    @After
    public void cleanUp() {
        board.onCleared();
        repository.shutdown();
        ArchTaskExecutor.getInstance().setDelegate(null);
    }

    @Test
    public void failedStrokeIsRetriedWithItsOriginalPointsAndStyleOnce() throws Exception {
        PendingStroke stroke = new PendingStroke(0xff2356a0, 12f,
                Arrays.asList(new StrokePoint(100, 140), new StrokePoint(330, 270)));
        failNextSave.set(true);
        board.addStroke(stroke, () -> assertEquals(Collections.singletonList(stroke), board.failedStrokeDrafts()));
        deliverNextResult();

        assertEquals(SubmitResult.Status.FAILED, board.observeSubmission().getValue().status());
        assertEquals(Collections.singletonList(stroke), board.failedStrokeDrafts());
        assertEquals(0, board.observeBoard().getValue().strokeCount());

        board.retryFailedStrokes();
        board.retryFailedStrokes();
        deliverNextResult();

        assertTrue(board.observeSubmission().getValue().isSavedLocally());
        assertTrue(board.failedStrokeDrafts().isEmpty());
        assertEquals(1, board.observeBoard().getValue().strokeCount());
        Stroke saved = board.observeBoard().getValue().visibleStrokes().get(0);
        assertEquals(stroke.points(), saved.points());
        assertEquals(stroke.color(), saved.color());
        assertEquals(stroke.width(), saved.width(), 0);
        assertNull(callbacks.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test
    public void selectingAnotherPageKeepsItsStrokesIndependent() throws Exception {
        String otherPage = "second-page";
        repository.applySnapshot(new RoomSnapshot(otherPage, 1, Collections.emptyList(),
                Collections.emptySet(), 0, 0));
        PendingStroke first = PendingStroke.dotOf(80, 120);
        PendingStroke second = PendingStroke.dotOf(200, 250);
        board.addStroke(first, null);
        deliverNextResult();
        board.selectPage(otherPage);
        board.addStroke(second, null);
        deliverNextResult();
        assertEquals(1, board.observeBoard().getValue().strokeCount());
        assertEquals(second.points(), board.observeBoard().getValue().visibleStrokes().get(0).points());
        board.selectPage(ROOM);
        assertEquals(1, board.observeBoard().getValue().strokeCount());
        assertEquals(first.points(), board.observeBoard().getValue().visibleStrokes().get(0).points());
    }

    @Test
    public void undoRemovesOnlyOwnVisibleStrokesEvenWhenRemoteStrokeIsNewer() throws Exception {
        PendingStroke first = PendingStroke.dotOf(80, 120);
        PendingStroke second = PendingStroke.dotOf(200, 250);
        board.addStroke(first, null);
        deliverNextResult();
        board.addStroke(second, null);
        deliverNextResult();

        Stroke remote = new Stroke("00000000-0000-4000-8000-000000000008", "other-device",
                8L, Stroke.DEFAULT_COLOR, Stroke.DEFAULT_WIDTH, first.points());
        repository.applySnapshot(new RoomSnapshot(ROOM, 1, Collections.singletonList(remote),
                Collections.emptySet(), remote.counter(), 0));
        assertEquals(3, board.observeBoard().getValue().strokeCount());

        board.undoLastStroke();
        deliverNextResult();
        assertEquals(2, board.observeBoard().getValue().strokeCount());
        assertEquals(first.points(), board.observeBoard().getValue().visibleStrokes().get(0).points());

        board.undoLastStroke();
        deliverNextResult();
        assertEquals(Collections.singletonList(remote), board.observeBoard().getValue().visibleStrokes());
        assertNull(board.observeBoard().getValue().lastOwnStrokeId());

        board.undoLastStroke();
        assertNull(callbacks.poll(100, TimeUnit.MILLISECONDS));
        assertFalse(board.observeSubmitting().getValue());
    }

    @Test
    public void retryFailureKeepsOnePreviewAndDiscardLeavesTheSavedStroke() throws Exception {
        PendingStroke first = PendingStroke.dotOf(80, 120);
        PendingStroke second = PendingStroke.dotOf(200, 250);
        failNextSave.set(true);
        board.addStroke(first, null);
        deliverNextResult();
        failNextSave.set(true);
        board.addStroke(second, null);
        deliverNextResult();
        assertEquals(Arrays.asList(first, second), board.failedStrokeDrafts());

        failNextSave.set(true);
        board.retryFailedStrokes();
        deliverNextResult();
        deliverNextResult();

        assertFalse(board.observeSubmitting().getValue());
        assertEquals(Collections.singletonList(first), board.failedStrokeDrafts());
        assertEquals(1, board.observeBoard().getValue().strokeCount());
        board.discardFailedStrokes();
        assertTrue(board.failedStrokeDrafts().isEmpty());
        assertEquals(second.points(), board.observeBoard().getValue().visibleStrokes().get(0).points());
    }

    private void deliverNextResult() throws Exception {
        Runnable callback = callbacks.poll(5, TimeUnit.SECONDS);
        assertNotNull("Missing stroke save result", callback);
        callback.run();
    }
}
