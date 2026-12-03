package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.view.MotionEvent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;

import cn.edu.btbu.whiteboard.data.model.PendingStroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

@RunWith(AndroidJUnit4.class)
public class BoardScreenTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();

    @Test
    public void canceledWritingDoesNotSubmit() {
        List<PendingStroke> strokes = new ArrayList<>();
        instrumentation.runOnMainSync(() -> {
            LocalInkView view = createView(300, 300);
            collectStrokes(view, strokes);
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
            LocalInkView smallView = createView(300, 300);
            collectStrokes(smallView, small);
            send(smallView, MotionEvent.ACTION_DOWN, 75, 225);
            send(smallView, MotionEvent.ACTION_UP, 75, 225);

            LocalInkView largeView = createView(600, 600);
            collectStrokes(largeView, large);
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
            LocalInkView view = createView(500, 300);
            collectStrokes(view, strokes);
            send(view, MotionEvent.ACTION_DOWN, 10, 10);
            send(view, MotionEvent.ACTION_UP, 10, 10);
        });
        assertTrue(strokes.isEmpty());
    }

    private LocalInkView createView(int width, int height) {
        LocalInkView view = new LocalInkView(instrumentation.getTargetContext(), null);
        view.layout(0, 0, width, height);
        return view;
    }

    private static void collectStrokes(LocalInkView view, List<PendingStroke> strokes) {
        view.setOnStrokeFinished((stroke, done) -> {
            strokes.add(stroke);
            done.run();
        });
    }

    private static void send(LocalInkView view, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }
}
