package cn.edu.btbu.whiteboard.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.view.MotionEvent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.runner.RunWith;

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
            view.setOnStrokeFinished(strokes::add);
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
            view.setOnStrokeFinished(strokes::add);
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

    private LocalInkView createView() {
        LocalInkView view = new LocalInkView(instrumentation.getTargetContext(), null);
        view.layout(0, 0, 300, 200);
        return view;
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
