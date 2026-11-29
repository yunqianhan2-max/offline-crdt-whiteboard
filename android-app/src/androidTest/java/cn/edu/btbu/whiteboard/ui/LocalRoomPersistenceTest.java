package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.room.Room;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.CanonicalUpdateHasher;
import cn.edu.btbu.whiteboard.data.RoomBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.data.model.ApplyResult;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.SubmitResult;
import cn.edu.btbu.whiteboard.sync.RoomApi;

@RunWith(AndroidJUnit4.class)
public class LocalRoomPersistenceTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private final String dbName = "local-room-test-" + UUID.randomUUID() + ".db";
    private BoardDatabase database;
    private LocalRoomStore rooms;
    private RoomBoardRepository repository;

    @Test
    public void onlineRoomKeepsItsCodeAndBecomesOpenableAfterSnapshot() throws Exception {
        openDatabase();
        RoomApi.RoomInfo info = new RoomApi.RoomInfo("42", "abc234");
        RoomEntity created = RoomEntryModel.rememberOnlineRoom(database, info);
        assertEquals("ABC234", created.roomCode);
        assertFalse(created.isOpenableOffline());

        repository.openRoom(created.roomId);
        SubmitResult premature = awaitResult(callback ->
                repository.submitStroke(created.roomId, PendingStroke.dotOf(80, 90), callback));
        assertEquals(SubmitResult.Status.ROOM_NOT_INITIALIZED, premature.status());

        assertEquals(ApplyResult.APPLIED, repository.applySnapshot(new RoomSnapshot(
                created.roomId, 1, Collections.emptyList(), Collections.emptySet(), 0, 0)));
        RoomEntity remembered = RoomEntryModel.rememberOnlineRoom(database, info);
        assertTrue(remembered.isOpenableOffline());
        closeDatabase();

        openDatabase();
        RoomEntity restored = database.boardDao().findRoom(info.roomId());
        assertNotNull(restored);
        assertEquals("ABC234", restored.roomCode);
        assertTrue(restored.isOpenableOffline());
    }

    @Test
    public void roomCodeStrokesAndEraseSurviveClosingAndReopeningDatabase() throws Exception {
        openDatabase();
        RoomEntity first = rooms.create();
        RoomEntity second = rooms.create();
        repository.openRoom(first.roomId);
        SubmitResult erasedStroke = await(callback ->
                repository.submitStroke(first.roomId, PendingStroke.dotOf(80, 90), callback));
        SubmitResult visibleStroke = await(callback ->
                repository.submitStroke(first.roomId, PendingStroke.dotOf(320, 400), callback));
        String erasedId = database.boardDao().findOutbox(first.roomId, erasedStroke.opIds().get(0))
                .toBoardUpdate().stroke().strokeId();
        String visibleId = database.boardDao().findOutbox(first.roomId, visibleStroke.opIds().get(0))
                .toBoardUpdate().stroke().strokeId();
        SubmitResult erase = await(callback ->
                repository.submitErase(first.roomId, Collections.singleton(erasedId), callback));
        closeDatabase();

        openDatabase();
        RoomEntity restored = rooms.findOpenable(" " + first.roomCode.toLowerCase(Locale.ROOT) + " ");
        assertNotNull(restored);
        assertEquals(first.roomId, restored.roomId);
        assertNull(rooms.findOpenable("invalid code"));

        repository.openRoom(restored.roomId);
        BoardSnapshot snapshot = awaitInitializedBoard(restored.roomId);
        assertEquals(1, snapshot.strokeCount());
        assertEquals(visibleId, snapshot.visibleStrokes().get(0).strokeId());
        assertEquals(320f, snapshot.visibleStrokes().get(0).points().get(0).x(), 0f);
        assertEquals(Arrays.asList(erasedStroke.opIds().get(0), visibleStroke.opIds().get(0),
                        erase.opIds().get(0)),
                database.boardDao().outbox(restored.roomId).stream()
                        .map(entry -> entry.opId)
                        .collect(Collectors.toList()));

        repository.openRoom(second.roomId);
        assertEquals(0, awaitInitializedBoard(second.roomId).strokeCount());
    }

    @After
    public void cleanUp() {
        closeDatabase();
        context.deleteDatabase(dbName);
    }

    private void openDatabase() {
        database = Room.databaseBuilder(context, BoardDatabase.class, dbName).build();
        rooms = new LocalRoomStore(database);
        repository = new RoomBoardRepository(database.boardDao(), database::runInTransaction,
                new CanonicalUpdateHasher(), Runnable::run);
    }

    private void closeDatabase() {
        if (repository != null) {
            repository.shutdown();
            repository = null;
            database.close();
        }
    }

    private BoardSnapshot awaitInitializedBoard(String roomId) throws Exception {
        LiveData<BoardSnapshot> board = repository.observeBoard(roomId);
        CountDownLatch ready = new CountDownLatch(1);
        AtomicReference<BoardSnapshot> result = new AtomicReference<>();
        Observer<BoardSnapshot> observer = snapshot -> {
            if (snapshot.initialized()) {
                result.set(snapshot);
                ready.countDown();
            }
        };
        instrumentation.runOnMainSync(() -> board.observeForever(observer));
        try {
            assertTrue("Room should publish a restored snapshot", ready.await(5, TimeUnit.SECONDS));
            return result.get();
        } finally {
            instrumentation.runOnMainSync(() -> board.removeObserver(observer));
        }
    }

    private SubmitResult await(Submission submission) throws Exception {
        SubmitResult result = awaitResult(submission);
        assertTrue(result.toString(), result.isSavedLocally());
        return result;
    }

    private SubmitResult awaitResult(Submission submission) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<SubmitResult> result = new AtomicReference<>();
        submission.run(outcome -> {
            result.set(outcome);
            done.countDown();
        });
        assertTrue("Room should complete the submission", done.await(5, TimeUnit.SECONDS));
        return result.get();
    }

    private interface Submission {
        void run(BoardRepository.SubmitCallback callback);
    }
}
