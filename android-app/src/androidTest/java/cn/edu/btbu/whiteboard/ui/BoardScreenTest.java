package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;

import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

@RunWith(AndroidJUnit4.class)
public class BoardScreenTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test
    public void paperFitsPortraitAndItsSizeStaysStableWhenFirstBackgroundLoads() {
        instrumentation.runOnMainSync(() -> {
            BoardViewport viewport = new BoardViewport(instrumentation.getTargetContext(), null);
            LocalInkView editor = new LocalInkView(viewport.getContext(), null);
            List<PendingStroke> strokes = new ArrayList<>();
            editor.setOnStrokeFinished((stroke, done) -> {
                strokes.add(stroke);
                done.run();
            });
            viewport.addView(editor);
            viewport.initialize(editor, null);
            viewport.setPages(Collections.singletonList(new BoardFiles.Page("1", "0")), 0);
            viewport.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY));
            viewport.layout(0, 0, 400, 700);
            assertEquals(400, editor.getWidth());
            assertEquals(400, editor.getHeight());
            assertEquals(0f, editor.getX(), 0.01f);
            assertEquals(150f, editor.getY(), 0.01f);
            for (int x : new int[]{2, 398}) {
                for (int y : new int[]{152, 548}) {
                    send(viewport, MotionEvent.ACTION_DOWN, x, y);
                    send(viewport, MotionEvent.ACTION_UP, x, y);
                }
            }
            assertEquals(4, strokes.size());

            viewport.setPages(Collections.singletonList(new BoardFiles.Page("1", "1")), 0);
            viewport.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY));
            viewport.layout(0, 0, 400, 700);
            assertEquals(400, editor.getWidth());
            assertEquals(150f, editor.getY(), 0.01f);

            Bitmap idle = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
            Bitmap beforePinch = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
            try {
                editor.draw(new Canvas(idle));
                send(viewport, MotionEvent.ACTION_DOWN, 100, 300);
                send(viewport, MotionEvent.ACTION_MOVE, 200, 330);
                editor.draw(new Canvas(beforePinch));
                assertTrue("The first contact must not draw during the pinch grace period", idle.sameAs(beforePinch));
                send(viewport, MotionEvent.ACTION_CANCEL, 200, 330);
                assertEquals(4, strokes.size());
            } finally {
                idle.recycle();
                beforePinch.recycle();
            }
        });
    }

    @Test
    public void canceledWritingDoesNotSubmit() {
        List<PendingStroke> strokes = new ArrayList<>();
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView(300, 300, strokes);
            send(view, MotionEvent.ACTION_DOWN, 60, 80);
            send(view, MotionEvent.ACTION_MOVE, 180, 220);
            send(view, MotionEvent.ACTION_CANCEL, 180, 220);
        });
        assertTrue(strokes.isEmpty());
    }

    @Test
    public void relativeCoordinatesStayStableAcrossCanvasSizes() {
        List<PendingStroke> small = new ArrayList<>();
        List<PendingStroke> large = new ArrayList<>();
        instrumentation.runOnMainSync(() -> {
            LocalInkView smallView = createView(300, 300, small);
            send(smallView, MotionEvent.ACTION_DOWN, 75, 225);
            send(smallView, MotionEvent.ACTION_UP, 75, 225);

            LocalInkView largeView = createView(600, 600, large);
            send(largeView, MotionEvent.ACTION_DOWN, 150, 450);
            send(largeView, MotionEvent.ACTION_UP, 150, 450);
        });

        assertEquals(1, small.size());
        assertEquals(1, large.size());
        assertEquals(new StrokePoint(250, 750), small.get(0).points().get(0));
        assertEquals(small.get(0).points(), large.get(0).points());
    }

    @Test
    public void touchOutsidePaperDoesNotCreateStroke() {
        List<PendingStroke> strokes = new ArrayList<>();
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView(500, 300, strokes);
            send(view, MotionEvent.ACTION_DOWN, 10, 10);
            send(view, MotionEvent.ACTION_UP, 10, 10);
        });
        assertTrue(strokes.isEmpty());
    }

    private LocalInkView createView(int width, int height, List<PendingStroke> strokes) {
        LocalInkView view = new LocalInkView(instrumentation.getTargetContext(), null);
        view.setOnStrokeFinished((stroke, done) -> {
            strokes.add(stroke);
            done.run();
        });
        view.layout(0, 0, width, height);
        return view;
    }

    private static void send(View view, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }
}
