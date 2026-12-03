package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import android.app.Instrumentation;
import android.content.Intent;
import android.view.MotionEvent;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.runner.RunWith;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

@RunWith(AndroidJUnit4.class)
public class LocalInkViewEraserTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test
    public void eraserSubmitsOneLogicalTrailOnlyOnRelease() {
        List<List<StrokePoint>> erased = new ArrayList<>();
        List<PendingStroke> strokes = new ArrayList<>();
        AtomicInteger callbacksBeforeRelease = new AtomicInteger();
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView();
            view.setOnEraseFinished(erased::add);
            view.setOnStrokeFinished((stroke, done) -> {
                strokes.add(stroke);
                done.run();
            });
            view.setEraserEnabled(true);

            send(view, MotionEvent.ACTION_DOWN, 150, 100);
            send(view, MotionEvent.ACTION_MOVE, 190, 100);
            callbacksBeforeRelease.set(erased.size());
            send(view, MotionEvent.ACTION_UP, 190, 100);
        });
        assertEquals(0, callbacksBeforeRelease.get());
        assertEquals(1, erased.size());
        assertEquals(2, erased.get(0).size());
        assertEquals(new StrokePoint(500, 500), erased.get(0).get(0));
        assertEquals(new StrokePoint(700, 500), erased.get(0).get(1));
        assertTrue(strokes.isEmpty());
    }

    @Test
    public void canceledEraserDoesNotSubmitAndPenStillWorks() {
        List<List<StrokePoint>> erased = new ArrayList<>();
        List<PendingStroke> strokes = new ArrayList<>();
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView();
            view.setOnEraseFinished(erased::add);
            view.setOnStrokeFinished((stroke, done) -> {
                strokes.add(stroke);
                done.run();
            });
            view.setEraserEnabled(true);
            send(view, MotionEvent.ACTION_DOWN, 150, 100);
            send(view, MotionEvent.ACTION_MOVE, 180, 110);
            send(view, MotionEvent.ACTION_CANCEL, 180, 110);
            send(view, MotionEvent.ACTION_UP, 180, 110);

            view.setEraserEnabled(false);
            send(view, MotionEvent.ACTION_DOWN, 150, 100);
            send(view, MotionEvent.ACTION_UP, 150, 100);
        });
        assertEquals(1, strokes.size());
        assertEquals(1, strokes.get(0).points().size());
        assertTrue(erased.isEmpty());
    }

    @Test
    public void releasedInkStaysVisibleWhileSaving() {
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView();
            List<PendingStroke> strokes = new ArrayList<>();
            List<Runnable> completions = new ArrayList<>();
            view.setPenStyle(Color.RED, 20);
            view.setOnStrokeFinished((stroke, done) -> {
                strokes.add(stroke);
                completions.add(done);
            });

            send(view, MotionEvent.ACTION_DOWN, 100, 70);
            send(view, MotionEvent.ACTION_UP, 100, 70);
            send(view, MotionEvent.ACTION_DOWN, 170, 130);
            send(view, MotionEvent.ACTION_UP, 170, 130);
            Bitmap screen = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(screen);
            view.draw(canvas);
            assertEquals(Color.RED, screen.getPixel(100, 70));
            assertEquals(Color.RED, screen.getPixel(170, 130));

            PendingStroke first = strokes.get(0);
            view.setStrokes(Collections.singletonList(
                    new Stroke("first", "device", 1, first.color(), first.width(), first.points())));
            completions.get(0).run();
            view.draw(canvas);
            assertEquals(Color.RED, screen.getPixel(100, 70));
            assertEquals(Color.RED, screen.getPixel(170, 130));

            completions.get(1).run();
            view.draw(canvas);
            assertEquals(Color.RED, screen.getPixel(100, 70));
            assertTrue(screen.getPixel(170, 130) != Color.RED);
        });
    }

    @Test
    public void pixelEraserRevealsBackgroundAndPreservesLaterInkInExport() {
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView();
            Bitmap paper = Bitmap.createBitmap(10, 10,
                    Bitmap.Config.ARGB_8888);
            paper.eraseColor(Color.BLUE);
            view.setBoardBackground(paper);
            List<StrokePoint> line = Arrays.asList(new StrokePoint(100,500), new StrokePoint(900,500));
            List<StrokePoint> center = Collections.singletonList(new StrokePoint(500,500));
            view.setStrokes(Arrays.asList(
                    new Stroke("a","d",1,Color.RED,24,line),
                    new Stroke("b","d",2,LocalInkView.PIXEL_ERASE,80,center),
                    new Stroke("c","d",3,Color.BLACK,8,center)));
            Bitmap exported = view.exportBoard();
            assertEquals(Color.RED, exported.getPixel(300, 500));
            assertEquals(Color.BLUE, exported.getPixel(520, 500));
            assertEquals(Color.BLACK, exported.getPixel(500, 500));
        });
    }

    @Test
    public void exportedFormatsReopenAsFileBackgrounds() throws Exception {
        WhiteboardApp app = WhiteboardApp.from(instrumentation.getTargetContext());
        Bitmap image = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.BLUE);
        for (String format : Arrays.asList("png", "jpg", "pdf")) {
            BoardFiles files = new BoardFiles(app, "round-trip-test-" + UUID.randomUUID(), false);
            File file = File.createTempFile("export", "." + format, app.getCacheDir());
            try {
                try (FileOutputStream output = new FileOutputStream(file)) {
                    LocalBoardActivity.writeExport(image, format, output);
                }
                Uri uri = Uri.fromFile(file);
                BoardFiles.Addition added = files.importFile(uri);
                assertEquals(1, added.pages().size());
                Bitmap restored = files.cachedImage(added.pages().get(0));
                assertEquals(1000, restored.getWidth());
                assertTrue(Color.blue(restored.getPixel(500,500)) >= 250);
            } finally {
                file.delete();
            }
        }
    }

    @Test
    public void importsAllPdfPagesInOrderAndKeepsNewBlankPagesAfterReopen() throws Exception {
        WhiteboardApp app = WhiteboardApp.from(instrumentation.getTargetContext());
        String room = "local:page-test:" + UUID.randomUUID();
        app.previewRooms().localRooms().database().boardDao()
                .upsertRoom(new RoomEntity(room, null, true, System.currentTimeMillis()));
        BoardFiles files = new BoardFiles(app, room, false);
        File pdf = File.createTempFile("multipage", ".pdf", app.getCacheDir());
        try {
            int[] colors = {Color.RED, Color.GREEN, Color.BLUE};
            PdfDocument document = new PdfDocument();
            try (FileOutputStream out = new FileOutputStream(pdf)) {
                for (int i = 0; i < colors.length; i++) {
                    PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(80, 100, i + 1).create());
                    page.getCanvas().drawColor(colors[i]);
                    document.finishPage(page);
                }
                document.writeTo(out);
            } finally {
                document.close();
            }
            BoardFiles.Addition imported = files.importFile(Uri.fromFile(pdf));
            assertEquals(room, imported.firstPageId());
            assertEquals(3, imported.pages().size());
            BoardFiles.Addition blank = files.addBlankPage();
            BoardFiles reopened = new BoardFiles(app, room, false);
            List<BoardFiles.Page> pages = reopened.cachedPages();
            assertEquals(4, pages.size());
            assertEquals(blank.firstPageId(), pages.get(3).id());
            assertTrue(reopened.cachedImage(pages.get(3)) == null);
            for (int i = 0; i < colors.length; i++) {
                assertEquals(colors[i], reopened.cachedImage(pages.get(i)).getPixel(400, 500));
            }
            BoardFiles.Addition appended = reopened.importFile(Uri.fromFile(pdf));
            assertEquals(7, appended.pages().size());
            assertEquals(pages, appended.pages().subList(0, 4));

            Intent intent = new Intent(app, LocalBoardActivity.class)
                    .putExtra(RoomActivity.EXTRA_ROOM_CODE, "PAGE23")
                    .putExtra(RoomActivity.EXTRA_ROOM_ID, room);
            CountDownLatch blankAdded = new CountDownLatch(1);
            try (ActivityScenario<LocalBoardActivity> scenario = ActivityScenario.launch(intent)) {
                scenario.onActivity(activity -> {
                    TextView pageNumber = activity.findViewById(R.id.page_number);
                    assertEquals("1 / 7", pageNumber.getText().toString());
                    BoardViewport viewport = activity.findViewById(R.id.viewport);
                    LocalInkView editor = activity.findViewById(R.id.ink_view);
                    float x = viewport.getWidth() / 2f, y = viewport.getHeight() / 2f;
                    send(viewport, MotionEvent.ACTION_DOWN, x, y);
                    send(viewport, MotionEvent.ACTION_MOVE, x, y - viewport.getWidth());
                    send(viewport, MotionEvent.ACTION_UP, x, y - viewport.getWidth());
                    assertTrue(!"1 / 7".contentEquals(pageNumber.getText()));
                    assertTrue("Adjacent pages are laid out together", viewport.getChildCount() >= 2);
                    activity.findViewById(R.id.draw).performClick();
                    AtomicInteger submissions = new AtomicInteger();
                    editor.setOnStrokeFinished((stroke, done) -> submissions.incrementAndGet());
                    send(viewport, MotionEvent.ACTION_DOWN, x - 40, y);
                    twoFingers(viewport, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), x, y, 40);
                    twoFingers(viewport, MotionEvent.ACTION_MOVE, x, y, 80);
                    assertEquals(2f, editor.getScaleX(), 0.01f);
                    twoFingers(viewport, MotionEvent.ACTION_MOVE, x, y, 30);
                    assertEquals(0.75f, editor.getScaleX(), 0.01f);
                    twoFingers(viewport, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), x, y, 30);
                    send(viewport, MotionEvent.ACTION_UP, x - 30, y);
                    assertEquals(0, submissions.get());
                    pageNumber.addTextChangedListener(new android.text.TextWatcher() {
                        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
                        @Override public void afterTextChanged(android.text.Editable text) {
                            if ("8 / 8".contentEquals(text)) blankAdded.countDown();
                        }
                    });
                    activity.findViewById(R.id.add_blank_page).performClick();
                });
                assertTrue("The blank page button should open a new canvas", blankAdded.await(5, TimeUnit.SECONDS));
                scenario.recreate();
                scenario.onActivity(activity -> {
                    TextView pageNumber = activity.findViewById(R.id.page_number);
                    assertEquals("8 / 8", pageNumber.getText().toString());
                });
            }
        } finally {
            pdf.delete();
        }
    }

    private LocalInkView createView() {
        LocalInkView view = new LocalInkView(instrumentation.getTargetContext(), null);
        view.layout(0, 0, 300, 200);
        return view;
    }

    private static void twoFingers(android.view.View view, int action, float x, float y, float radius) {
        MotionEvent.PointerProperties[] fingers = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for (int i = 0; i < 2; i++) {
            fingers[i] = new MotionEvent.PointerProperties();
            fingers[i].id = i;
            fingers[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = x + (i == 0 ? -radius : radius);
            coords[i].y = y;
        }
        MotionEvent event = MotionEvent.obtain(0, 0, action, 2, fingers, coords, 0, 0,
                1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    private static void send(android.view.View view, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }
}
