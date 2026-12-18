package cn.edu.btbu.whiteboard.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.view.MotionEvent;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.RoomPresence;
import cn.edu.btbu.whiteboard.core.VersionStamp;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;

final class RoomObjectLayer {
    interface Host {
        void text(String initial, String title, Consumer<String> accept);
        void selected(BoardObject object);
        void invalidate();
    }

    static final int[] NOTE_COLORS = {0xfffff0b8, 0xfff2d9e5, 0xffddeedb, 0xffdfe9fc, 0xffe7ddf6, 0xfffaddc8};
    private final ObjectScene scene = new ObjectScene();
    private final Paint outlines = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Host host;
    private final SharedRoomObjects store;
    private final Deque<Action> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private ObjectBoardState board;
    private List<BoardObject> objects = Collections.emptyList();
    private BoardObject selected, clipboard;
    private ObjectType tool;
    private boolean handles, resizing, saving;
    private float startX, startY;
    private RectF original, draft;
    int noteColor = NOTE_COLORS[0], shapeColor = 0xffdad0fb, textColor = ObjectScene.INK;
    float fontSize = 24;

    RoomObjectLayer(SharedRoomObjects store, Host host) {
        this.store = store;
        this.host = host;
    }

    void clearPage() {
        board = null;
        objects = Collections.emptyList();
        saving = false;
        undo.clear();
        redo.clear();
        cancel();
        select(null);
    }

    void show(ObjectBoardState state) {
        board = state;
        objects = state.getVisibleObjects();
        scene.reset();
        if (selected != null) {
            BoardObject latest = state.getObjects().get(selected.getObjectId());
            select(latest == null || Boolean.FALSE.equals(latest.get(VISIBLE)) ? null : latest);
        } else host.invalidate();
    }

    void tool(boolean use, ObjectType type) {
        handles = use;
        tool = type;
        cancel();
        if (type != null || !use) select(null);
    }

    boolean handlesTouch() { return handles; }
    boolean canUndo() { return !undo.isEmpty() && !saving; }
    boolean canRedo() { return !redo.isEmpty() && !saving; }
    boolean canPaste() { return clipboard != null; }

    void touch(int action, float x, float y, float tolerance) {
        if (board == null || saving) return;
        if (action == MotionEvent.ACTION_DOWN) {
            startX = x;
            startY = y;
            original = null;
            draft = null;
            resizing = false;
            if (tool == null) {
                if (selected != null && !locked(selected)) {
                    RectF box = ObjectScene.bounds(selected);
                    resizing = Math.hypot(x - box.right, y - box.bottom) < tolerance * 1.6;
                }
                if (!resizing) select(hit(x, y, tolerance));
                if (selected != null && !locked(selected)) original = ObjectScene.bounds(selected);
            }
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            float dx = x - startX, dy = y - startY;
            if (tool != null) {
                draft = new RectF(Math.min(startX, x), Math.min(startY, y),
                        Math.max(startX + 1, x), Math.max(startY + 1, y));
                if (x < startX) draft.right = Math.max(draft.left + 1, startX);
                if (y < startY) draft.bottom = Math.max(draft.top + 1, startY);
            } else if (original != null && Math.hypot(dx, dy) > tolerance / 2) {
                draft = new RectF(original);
                if (resizing) {
                    draft.right = Math.max(draft.left + 18, Math.min(1000, draft.right + dx));
                    draft.bottom = Math.max(draft.top + 18, Math.min(1000, draft.bottom + dy));
                } else draft.offsetTo(clamp(original.left + dx, 1000 - draft.width()),
                        clamp(original.top + dy, 1000 - draft.height()));
            }
            if (action == MotionEvent.ACTION_UP) {
                if (tool != null) create(tool, x, y, Math.hypot(dx, dy) > tolerance);
                else if (draft != null && selected != null) {
                    if (resizing) change(selected, SIZE, new Size(draft.width(), draft.height()));
                    else change(selected, POSITION, new Position(draft.left, draft.top));
                }
                cancel();
            }
        } else if (action == MotionEvent.ACTION_CANCEL) cancel();
        host.invalidate();
    }

    void editText() {
        BoardObject object = selected;
        if (object != null && ObjectScene.hasText(object.getType()) && !locked(object)) {
            ObjectBoardState active = board;
            host.text(ObjectScene.value(object, TEXT, ""), "编辑文字", value -> {
                if (samePage(active)) change(object, TEXT, value);
            });
        }
    }

    void copy() { if (selected != null) clipboard = selected; }

    void paste() {
        if (clipboard == null || board == null) return;
        Edit copy = Edit.copy(clipboard);
        Map<ObjectProperty<?>, Object> values = new HashMap<>(copy.values);
        Position from = clipboard.get(POSITION);
        Size size = clipboard.get(SIZE);
        values.put(POSITION, new Position(clamp(from.getX() + 28, 1000 - size.getWidth()),
                clamp(from.getY() + 28, 1000 - size.getHeight())));
        values.put(LOCKED, false);
        add(new Edit(copy.id, copy.type, values));
    }

    void toggleLock() { if (selected != null) change(selected, LOCKED, !locked(selected)); }
    void remove() { if (selected != null && !locked(selected)) change(selected, VISIBLE, false); }

    void layer(boolean top) {
        if (selected == null || locked(selected) || objects.isEmpty()) return;
        BoardObject edge = objects.get(top ? objects.size() - 1 : 0);
        if (edge == selected) return;
        int layer = ObjectScene.value(edge, Z_ORDER, 0);
        if (top && layer < Integer.MAX_VALUE || !top && layer > Integer.MIN_VALUE) {
            change(selected, Z_ORDER, layer + (top ? 1 : -1));
        }
    }

    void undo() { history(undo, redo, true); }
    void redo() { history(redo, undo, false); }

    private void history(Deque<Action> from, Deque<Action> to, boolean inverse) {
        if (saving || board == null) return;
        while (!from.isEmpty()) {
            Action action = from.peek();
            Edit expected = inverse ? action.forward : action.inverse;
            Edit next = inverse ? action.inverse : action.forward;
            BoardObject current = board.getObjects().get(next.id);
            Map<ObjectProperty<?>, Object> eligible = new HashMap<>();
            if (current != null) {
                expected.values.forEach((property, value) -> {
                    var register = current.getProperties().get(property);
                    if (register != null && register.getVersion().equals(action.version)
                            && register.getValue().equals(value)) eligible.put(property, next.values.get(property));
                });
            }
            if (eligible.isEmpty()) {
                from.pop();
                continue;
            }
            Edit issued = new Edit(next.id, null, eligible);
            submit(issued, version -> {
                from.pop();
                action.version = version;
                to.push(action);
            });
            return;
        }
        host.selected(selected);
    }

    private void create(ObjectType type, float endX, float endY, boolean moved) {
        RectF area = draft;
        if (!moved) {
            float width = type == ObjectType.TEXT ? 260 : 220, height = type == ObjectType.TEXT ? 92 : 156;
            float left = clamp(startX - width / 2, 1000 - width), top = clamp(startY - height / 2, 1000 - height);
            area = new RectF(left, top, left + width, top + height);
        }
        boolean note = type == ObjectType.STICKY_NOTE;
        int fill = note ? noteColor : ObjectScene.isPath(type) ? textColor : shapeColor;
        Map<ObjectProperty<?>, Object> values = ObjectScene.values(area, fill, textColor, "", fontSize, 5);
        if (ObjectScene.isPath(type)) {
            float x = moved ? endX : Math.min(1000, startX + 165);
            float y = moved ? endY : startY;
            RectF box = new RectF(Math.min(startX, x), Math.min(startY, y),
                    Math.max(Math.min(startX, x) + 1, Math.max(startX, x)),
                    Math.max(Math.min(startY, y) + 1, Math.max(startY, y)));
            values.put(POSITION, new Position(box.left, box.top));
            values.put(SIZE, new Size(box.width(), box.height()));
            values.put(PATH, ObjectScene.encodePath(java.util.Arrays.asList(new PointF(startX, startY),
                    new PointF(x, y)), box, type));
        }
        if (ObjectScene.hasText(type)) {
            ObjectBoardState active = board;
            host.text("", note ? "创建便签" : "添加文字", value -> {
                if (!samePage(active) || type == ObjectType.TEXT && value.trim().isEmpty()) return;
                values.put(TEXT, value);
                add(Edit.create(type, values));
            });
        } else add(Edit.create(type, values));
    }

    private boolean samePage(ObjectBoardState previous) {
        return board != null && previous.getRoomId().equals(board.getRoomId());
    }

    private void add(Edit edit) {
        Edit inverse = new Edit(edit.id, null, Collections.singletonMap(VISIBLE, false));
        Edit forward = new Edit(edit.id, null, Collections.singletonMap(VISIBLE, true));
        apply(edit, new Action(inverse, forward));
    }

    private <T> void change(BoardObject object, ObjectProperty<T> property, T value) {
        T before = object.get(property);
        if (before == null || before.equals(value)) return;
        Edit next = new Edit(object.getObjectId(), null, Collections.singletonMap(property, value));
        apply(next, new Action(new Edit(next.id, null, Collections.singletonMap(property, before)), next));
    }

    private void apply(Edit edit, Action action) {
        submit(edit, version -> {
            action.version = version;
            undo.push(action);
            if (undo.size() > 100) undo.removeLast();
            redo.clear();
        });
    }

    private void submit(Edit edit, Consumer<VersionStamp> done) {
        if (saving || board == null) return;
        saving = true;
        store.edit(edit, state -> {
            saving = false;
            BoardObject committed = state.getObjects().get(edit.id);
            if (committed != null) {
                ObjectProperty<?> property = edit.values.keySet().iterator().next();
                done.accept(committed.getProperties().get(property).getVersion());
            }
            host.selected(selected);
        }, () -> {
            saving = false;
            host.selected(selected);
        });
    }

    private BoardObject hit(float x, float y, float tolerance) {
        for (int i = objects.size() - 1; i >= 0; i--) {
            BoardObject item = objects.get(i);
            if (scene.hit(item, ObjectScene.bounds(item), x, y, tolerance)) return item;
        }
        return null;
    }

    private static boolean locked(BoardObject object) { return ObjectScene.value(object, LOCKED, false); }
    private static float clamp(float value, float max) { return Math.max(0, Math.min(max, value)); }

    private void select(BoardObject object) {
        selected = object;
        host.selected(object);
        host.invalidate();
    }

    void cancel() {
        draft = original = null;
        resizing = false;
        host.invalidate();
    }

    void draw(Canvas canvas, boolean ui) {
        for (BoardObject item : objects) {
            RectF box = ui && item == selected && original != null && draft != null ? draft : ObjectScene.bounds(item);
            scene.draw(canvas, item, box, false);
        }
        if (!ui) return;
        if (selected != null) {
            RectF rect = draft != null && original != null ? draft : ObjectScene.bounds(selected);
            outline(canvas, rect, locked(selected) ? 0xff888097 : ObjectScene.PURPLE, !locked(selected));
        } else if (tool != null && draft != null) outline(canvas, draft, ObjectScene.PURPLE, false);
    }

    void drawPeerSelection(Canvas canvas, RoomPresence peer, int color) {
        if (board == null || peer.selectedId == null) return;
        BoardObject object = board.getObjects().get(peer.selectedId);
        if (object != null && object.isCreated() && !Boolean.FALSE.equals(object.get(VISIBLE))) {
            outline(canvas, ObjectScene.bounds(object), color, false);
        }
    }

    private void outline(Canvas canvas, RectF rect, int color, boolean handle) {
        outlines.setColor(color);
        outlines.setStyle(Paint.Style.STROKE);
        outlines.setStrokeWidth(3);
        canvas.drawRect(rect, outlines);
        if (handle) {
            outlines.setStyle(Paint.Style.FILL);
            canvas.drawCircle(rect.right, rect.bottom, 10, outlines);
        }
    }

    private static final class Action {
        final Edit inverse, forward;
        VersionStamp version;

        Action(Edit inverse, Edit forward) {
            this.inverse = inverse;
            this.forward = forward;
        }

    }
}
