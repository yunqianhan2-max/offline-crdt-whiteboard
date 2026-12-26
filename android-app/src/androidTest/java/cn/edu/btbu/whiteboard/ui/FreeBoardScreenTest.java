package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class FreeBoardScreenTest {
    @Test public void penUndoRedoAndReopenUseThePersistedCanvas() {
        Context context = ApplicationProvider.getApplicationContext();
        BoardDatabase db = WhiteboardApp.from(context).database();
        FreeBoardRepository store = new FreeBoardRepository(db);
        String id = store.create("手势回归", Collections.emptyList()).boardId;
        Intent intent = new Intent(context, FreeBoardActivity.class).putExtra(FreeBoardActivity.EXTRA_ID, id);
        try {
            try (ActivityScenario<FreeBoardActivity> scenario = ActivityScenario.launch(intent)) {
                waitUntil(() -> ready(scenario));
                scenario.onActivity(activity -> {
                    View root = activity.getWindow().getDecorView();
                    assertTrue(find(root, view -> "画笔".contentEquals(view.getContentDescription() == null
                            ? "" : view.getContentDescription())).performClick());
                    FreeCanvasView canvas = (FreeCanvasView) find(root, view -> view instanceof FreeCanvasView);
                    float x = canvas.getWidth() / 2f, y = canvas.getHeight() / 2f;
                    long down = SystemClock.uptimeMillis();
                    touch(canvas, down, MotionEvent.ACTION_DOWN, x, y);
                    touch(canvas, down, MotionEvent.ACTION_MOVE, x + 35, y + 30);
                    touch(canvas, down, MotionEvent.ACTION_UP, x + 75, y + 60);
                });
                ObjectBoardState drawn = awaitState(store, id, board -> board.getVisibleObjects().size() == 1);
                assertEquals(ObjectType.STROKE, drawn.getVisibleObjects().get(0).getType());
                clickWhenEnabled(scenario, "撤销");
                awaitState(store, id, board -> board.getVisibleObjects().isEmpty());
                clickWhenEnabled(scenario, "重做");
                awaitState(store, id, board -> board.getVisibleObjects().size() == 1);
            }
            try (ActivityScenario<FreeBoardActivity> reopened = ActivityScenario.launch(intent)) {
                waitUntil(() -> ready(reopened));
                assertEquals(1, store.load(id).getVisibleObjects().size());
            }
        } finally {
            db.freeBoardDao().delete(id);
        }
    }

    @Test public void exportUsesContrastingInkForTheChosenPaper() {
        Context context = ApplicationProvider.getApplicationContext();
        BoardDatabase db = WhiteboardApp.from(context).database();
        FreeBoardRepository store = new FreeBoardRepository(db);
        RectF box = new RectF(0, 0, 100, 100);
        var style = ObjectScene.values(box, ObjectScene.NIGHT_INK, ObjectScene.INK, "", 20, 8);
        style.put(ObjectProperty.PATH, ObjectScene.encodePath(List.of(new PointF(10, 50), new PointF(90, 50)),
                box, ObjectType.STROKE));
        String id = store.create("PNG", List.of(FreeBoardRepository.Edit.create(ObjectType.STROKE, style))).boardId;
        try {
            var objects = store.load(id).getVisibleObjects();
            Bitmap light = FreeCanvasView.render(objects, box, 160, 160, false, false);
            Bitmap dark = FreeCanvasView.render(objects, box, 160, 160, false, true);
            try {
                assertEquals(ObjectScene.INK, light.getPixel(80, 80));
                assertEquals(ObjectScene.NIGHT_INK, dark.getPixel(80, 80));
                assertNotEquals(light.getPixel(0, 0), dark.getPixel(0, 0));
                assertEquals(Integer.valueOf(ObjectScene.NIGHT_INK), objects.get(0).get(ObjectProperty.COLOR));
            } finally {
                light.recycle();
                dark.recycle();
            }
        } finally {
            db.freeBoardDao().delete(id);
        }
    }

    private static boolean ready(ActivityScenario<FreeBoardActivity> scenario) {
        boolean[] ready = {false};
        scenario.onActivity(activity -> ready[0] = find(activity.getWindow().getDecorView(),
                view -> view instanceof android.widget.TextView && "本机白板 · 已保存".contentEquals(
                        ((android.widget.TextView) view).getText())) != null);
        return ready[0];
    }

    private static void clickWhenEnabled(ActivityScenario<FreeBoardActivity> scenario, String label) {
        waitUntil(() -> {
            boolean[] clicked = {false};
            scenario.onActivity(activity -> {
                View target = find(activity.getWindow().getDecorView(), view -> view.isEnabled()
                        && view.getContentDescription() != null && label.contentEquals(view.getContentDescription()));
                if (target != null) clicked[0] = target.performClick();
            });
            return clicked[0];
        });
    }

    private static View find(View view, Predicate<View> condition) {
        if (condition.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), condition);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void touch(View view, long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        try { assertTrue(view.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }

    private static ObjectBoardState awaitState(FreeBoardRepository store, String id,
                                               Predicate<ObjectBoardState> complete) {
        waitUntil(() -> complete.test(store.load(id)));
        return store.load(id);
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Timed out waiting for the canvas");
    }
}
