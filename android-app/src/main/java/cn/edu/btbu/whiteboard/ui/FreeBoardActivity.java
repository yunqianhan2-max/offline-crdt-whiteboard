package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.ViewModelProvider;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository.Edit;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;

public final class FreeBoardActivity extends ComponentActivity implements FreeCanvasView.Listener {
    static final String EXTRA_ID = "free_board_id";
    private static final ExecutorService EXPORTS = Executors.newSingleThreadExecutor();

    private BoardChrome ui;
    private FreeCanvasView canvas;
    private FreeBoardModel model;
    private LinearLayout toolbar, properties;
    private View undo, redo;
    private TextView title, status, zoom;
    private BoardObject selected;
    private Edit clipboard;
    private ObjectType tool;
    private boolean eraser, fitted;
    private int penColor, fillColor = ObjectScene.COLORS[0];
    private float fontSize = 22, penWidth = 4;
    private String id, selectAfterSave;
    private SharedPreferences settings;
    private int exportMode;
    private String exportObjectId;
    private final ActivityResultLauncher<String> savePng = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("image/png"), uri -> {
                if (uri == null || model.state.getValue() == null) return;
                List<BoardObject> objects = model.state.getValue().getVisibleObjects();
                RectF area = exportMode == 0 ? ObjectScene.bounds(objects) : canvas.exportViewport();
                if (exportMode == 2) {
                    List<BoardObject> chosen = new ArrayList<>();
                    for (BoardObject object : objects) {
                        if (object.getObjectId().equals(exportObjectId)) chosen.add(object);
                    }
                    objects = chosen;
                    area = ObjectScene.bounds(objects);
                }
                if (area.isEmpty()) return;
                List<BoardObject> content = objects;
                RectF outputArea = area;
                EXPORTS.execute(() -> {
                    float ratio = outputArea.width() / outputArea.height();
                    int width = Math.max(96, Math.round(1600 * Math.min(1, ratio)));
                    int height = Math.max(96, Math.round(1600 * Math.min(1, 1 / ratio)));
                    Bitmap bitmap = FreeCanvasView.render(content, outputArea, width, height, false);
                    try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                        if (output == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            throw new IOException("Cannot write PNG");
                        }
                        toast("已导出 PNG");
                    } catch (IOException | RuntimeException failure) {
                        toast("导出失败，请重试");
                    } finally {
                        bitmap.recycle();
                    }
                });
            });

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        id = getIntent().getStringExtra(EXTRA_ID);
        if (id == null) { finish(); return; }
        if (saved != null) {
            exportMode = saved.getInt("exportMode");
            exportObjectId = saved.getString("exportObjectId");
        }
        ui = new BoardChrome(this);
        penColor = ui.dark ? 0xffe5dff4 : ObjectScene.INK;
        settings = getSharedPreferences("free_canvas", MODE_PRIVATE);
        model = new ViewModelProvider(this).get(FreeBoardModel.class);
        build();
        model.title.observe(this, title::setText);
        model.state.observe(this, state -> {
            canvas.setObjects(state.getVisibleObjects());
            if (!fitted) {
                fitted = true;
                if (!state.getVisibleObjects().isEmpty()) canvas.post(canvas::fitView);
            }
            if (selectAfterSave != null) {
                useTool(null, false);
                canvas.focus(selectAfterSave);
                selectAfterSave = null;
            }
            refresh();
        });
        model.busy.observe(this, saving -> refresh());
        model.error.observe(this, error -> {
            if (error != null) {
                selectAfterSave = null;
                status.setText(error);
            }
        });
        model.open(id);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("exportMode", exportMode);
        out.putString("exportObjectId", exportObjectId);
        super.onSaveInstanceState(out);
    }

    private void build() {
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.base);
        root.setFitsSystemWindows(true);
        root.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(12));
        setContentView(root);

        LinearLayout header = ui.row();
        View back = ui.tool("back", "返回", this::finish);
        header.addView(back, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(52)));
        LinearLayout name = ui.column();
        name.setPadding(ui.dp(12), 0, 0, 0);
        title = ui.label("自由白板", 19, ui.text, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setOnClickListener(v -> rename());
        status = ui.label("正在打开", 12, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        name.addView(title);
        name.addView(status);
        header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.tool("more", "白板", this::showBoardMenu),
                new LinearLayout.LayoutParams(ui.dp(50), ui.dp(52)));
        root.addView(header);

        FrameLayout stage = new FrameLayout(this);
        stage.setClipToOutline(true);
        ui.surface(stage, ui.base, 18, 0);
        canvas = new FreeCanvasView(this, ui.dark);
        canvas.listener(this);
        canvas.setGrid(settings.getInt("grid:" + id, FreeCanvasView.DOTS));
        canvas.setMiniMap(settings.getBoolean("minimap:" + id, true));
        stage.addView(canvas, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout history = ui.row();
        ui.surface(history, ui.card, 12, 3);
        undo = ui.tool("undo", "撤销", model::undo);
        redo = ui.tool("redo", "重做", model::redo);
        history.addView(undo, new LinearLayout.LayoutParams(ui.dp(47), ui.dp(48)));
        history.addView(redo, new LinearLayout.LayoutParams(ui.dp(47), ui.dp(48)));
        FrameLayout.LayoutParams historyPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        historyPosition.setMargins(ui.dp(8), ui.dp(12), 0, 0);
        stage.addView(history, historyPosition);
        zoom = ui.action("100%", this::showZoom);
        FrameLayout.LayoutParams zoomPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        zoomPosition.setMargins(ui.dp(8), 0, 0, ui.dp(8));
        stage.addView(zoom, zoomPosition);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        properties = ui.row();
        properties.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(properties, new LinearLayout.LayoutParams(-1, ui.dp(48)));
        toolbar = ui.row();
        toolbar.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        ui.surface(toolbar, ui.card, 18, 5);
        addTool("select", "选择", () -> useTool(null, false));
        addTool("pen", "画笔", () -> useTool(ObjectType.STROKE, false));
        addTool("note", "便签", () -> useTool(ObjectType.STICKY_NOTE, false));
        addTool("shape", "图形", this::showShapes);
        addTool("text", "文字", () -> useTool(ObjectType.TEXT, false));
        addTool("more", "工具", this::showTools);
        root.addView(toolbar);
        useTool(null, false);
    }

    private void addTool(String glyph, String label, Runnable click) {
        toolbar.addView(ui.tool(glyph, label, click), new LinearLayout.LayoutParams(0, ui.dp(50), 1));
    }

    private void refresh() {
        boolean busy = Boolean.TRUE.equals(model.busy.getValue());
        canvas.setEditing(model.state.getValue() != null && !busy);
        setEnabled(undo, !busy && model.canUndo());
        setEnabled(redo, !busy && model.canRedo());
        if (model.error.getValue() != null) status.setText(model.error.getValue());
        else if (model.state.getValue() == null) status.setText("正在打开");
        else status.setText(busy ? "正在保存…" : "本机白板 · 已保存");
    }

    private void setEnabled(View tool, boolean enabled) {
        tool.setEnabled(enabled);
        tool.setAlpha(enabled ? 1f : 0.38f);
    }

    private void useTool(ObjectType type, boolean erase) {
        tool = type;
        eraser = erase;
        canvas.setTool(type, erase);
        updatePen();
        int active;
        if (erase || type == ObjectType.HIGHLIGHT || type == ObjectType.LINE
                || type == ObjectType.ARROW || type == ObjectType.ELBOW) active = 5;
        else if (type == null) active = 0;
        else if (type == ObjectType.STROKE) active = 1;
        else if (type == ObjectType.STICKY_NOTE) active = 2;
        else if (type == ObjectType.TEXT) active = 4;
        else active = 3;
        for (int i = 0; i < toolbar.getChildCount(); i++) {
            View item = toolbar.getChildAt(i);
            item.setSelected(active == i);
            item.setBackgroundTintList(android.content.res.ColorStateList.valueOf(active == i ? ui.tint : ui.card));
        }
        updateProperties();
    }

    private void updatePen() {
        int color = tool != null && (ObjectScene.isPath(tool) || tool == ObjectType.TEXT) ? penColor : fillColor;
        canvas.setStyle(color, fontSize, tool == ObjectType.HIGHLIGHT ? penWidth * 4 : penWidth);
    }

    private void updateProperties() {
        properties.removeAllViews();
        if (selected != null && tool == null && !eraser) {
            boolean locked = ObjectScene.value(selected, LOCKED, false);
            if (!locked && ObjectScene.hasText(selected.getType())) addProperty("编辑文字", this::editText);
            if (!locked) addProperty("颜色", this::showColors);
            addProperty("对象选项", this::showObjectMenu);
        } else if (tool == ObjectType.TEXT) {
            addProperty("字色", this::showColors);
            addProperty("字号", () -> styleSlider(true));
        } else if (tool != null) {
            addProperty("颜色", this::showColors);
            if (ObjectScene.isPath(tool)) addProperty("线宽", () -> styleSlider(false));
        } else if (eraser) {
            properties.addView(ui.label("点击要擦除的对象", 13, ui.muted, false));
        } else {
            properties.addView(ui.label("点击选择 · 拖动空白平移 · 双指缩放", 13, ui.muted, false));
        }
    }

    private void addProperty(String name, Runnable click) {
        TextView view = ui.action(name, click);
        view.setMinHeight(ui.dp(40));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, ui.dp(40));
        params.setMarginEnd(ui.dp(6));
        properties.addView(view, params);
    }

    private void showShapes() {
        ObjectType[] shapes = {ObjectType.RECTANGLE, ObjectType.ELLIPSE, ObjectType.TRIANGLE, ObjectType.DIAMOND};
        choices("图形", new String[]{"矩形", "圆形", "三角形", "菱形"}, index -> useTool(shapes[index], false));
    }

    private void showTools() {
        choices("工具", new String[]{"橡皮擦", "荧光笔", "直线", "箭头", "折线", "粘贴对象"}, i -> {
            if (i == 0) useTool(null, true);
            else if (i == 5) paste();
            else {
                ObjectType[] types = {ObjectType.HIGHLIGHT, ObjectType.LINE, ObjectType.ARROW, ObjectType.ELBOW};
                useTool(types[i - 1], false);
            }
        });
    }

    private void showZoom() {
        choices("视角", new String[]{"放大", "缩小", "恢复 100%", "适应全部内容"}, i -> {
            if (i == 0) canvas.zoomBy(1.3f);
            else if (i == 1) canvas.zoomBy(1 / 1.3f);
            else if (i == 2) canvas.resetView();
            else canvas.fitView();
        });
    }

    private void showBoardMenu() {
        if (model.state.getValue() == null) {
            choices("打开白板", new String[]{"重试"}, i -> model.open(id));
            return;
        }
        choices("白板设置", new String[]{"重命名", "背景", canvas.hasMiniMap() ? "隐藏小地图" : "显示小地图",
                "导出 PNG"}, i -> {
            if (i == 0) rename();
            else if (i == 1) choices("画布背景", new String[]{"点阵", "网格", "纯色"}, grid -> {
                canvas.setGrid(grid);
                settings.edit().putInt("grid:" + id, grid).apply();
            });
            else if (i == 2) {
                boolean show = !canvas.hasMiniMap();
                canvas.setMiniMap(show);
                settings.edit().putBoolean("minimap:" + id, show).apply();
            } else {
                String[] ranges = selected == null ? new String[]{"全部内容", "当前视口"}
                        : new String[]{"全部内容", "当前视口", "所选对象"};
                choices("导出范围", ranges, range -> {
                    exportMode = range;
                    exportObjectId = range == 2 ? selected.getObjectId() : null;
                    savePng.launch("CoBoard.png");
                });
            }
        });
    }

    private void rename() {
        if (model.title.getValue() == null) return;
        input("白板名称", model.title.getValue(), 80, false, value -> {
            String name = value.trim();
            if (!name.isEmpty()) model.rename(name);
        });
    }

    private void editText() {
        BoardObject object = selected;
        if (object == null) return;
        input("编辑文字", ObjectScene.value(object, TEXT, ""), 1500, true,
                value -> transform(object.getObjectId(), Collections.singletonMap(TEXT, value)));
    }

    private void showColors() {
        String[] names = {"柔黄", "浅粉", "薰衣草", "薄荷", "天蓝", "深墨", "白色"};
        LinearLayout swatches = ui.row();
        swatches.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(12));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("颜色").setView(swatches)
                .setNegativeButton("取消", null).create();
        for (int i = 0; i < names.length; i++) {
            int color = i == names.length - 1 ? Color.WHITE : ObjectScene.COLORS[i];
            View swatch = new View(this);
            swatch.setContentDescription(names[i]);
            ui.clickable(swatch, color, 22, () -> {
                setColor(color);
                dialog.dismiss();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ui.dp(42), 1);
            params.setMarginEnd(ui.dp(4));
            swatches.addView(swatch, params);
        }
        dialog.show();
    }

    private void setColor(int color) {
        if (selected != null && tool == null) {
            Map<ObjectProperty<?>, Object> update = new HashMap<>();
            if (selected.getType() == ObjectType.TEXT) update.put(TEXT_COLOR, color);
            else {
                update.put(COLOR, color);
                if (selected.getType() == ObjectType.STICKY_NOTE) {
                    update.put(TEXT_COLOR, color == ObjectScene.INK ? Color.WHITE : ObjectScene.INK);
                }
            }
            transform(selected.getObjectId(), update);
        } else if (tool == ObjectType.TEXT || (tool != null && ObjectScene.isPath(tool))) {
            penColor = color;
        } else fillColor = color;
        updatePen();
    }

    private void styleSlider(boolean font) {
        BoardObject object = selected;
        ObjectProperty<Float> property = font ? FONT_SIZE : LINE_WIDTH;
        int min = font ? 12 : 1;
        int max = font ? 84 : 24;
        float initial = object == null ? (font ? fontSize : penWidth) : ObjectScene.value(object, property, 22f);
        SeekBar slider = new SeekBar(this);
        slider.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), ui.dp(8));
        slider.setMax(max - min);
        slider.setProgress(Math.round(initial) - min);
        slider.setContentDescription(font ? "字号" : "线宽");
        new AlertDialog.Builder(this).setTitle(font ? "字号" : "线宽").setView(slider)
                .setNegativeButton("取消", null).setPositiveButton("应用", (dialog, which) -> {
                    float value = min + slider.getProgress();
                    if (object != null) transform(object.getObjectId(), Collections.singletonMap(property, value));
                    else {
                        if (font) fontSize = value;
                        else penWidth = value;
                        updatePen();
                    }
                }).show();
    }

    private void showObjectMenu() {
        BoardObject object = selected;
        if (object == null) return;
        String objectId = object.getObjectId();
        if (ObjectScene.value(object, LOCKED, false)) {
            choices("对象选项", new String[]{"解锁", "复制"}, i -> {
                if (i == 0) transform(objectId, Collections.singletonMap(LOCKED, false));
                else clipboard = Edit.copy(object);
            });
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        menu(labels, actions, "复制", () -> {
            clipboard = Edit.copy(object);
            toast("已复制，可从工具菜单粘贴");
        });
        menu(labels, actions, "创建副本", () -> { clipboard = Edit.copy(object); paste(); });
        menu(labels, actions, "置顶", () -> moveLayer(object, true));
        menu(labels, actions, "置底", () -> moveLayer(object, false));
        menu(labels, actions, "旋转 15°", () -> transform(objectId,
                Collections.singletonMap(ROTATION, (ObjectScene.value(object, ROTATION, 0f) + 15f) % 360)));
        if (ObjectScene.hasText(object.getType())) menu(labels, actions, "字号", () -> styleSlider(true));
        if (ObjectScene.isPath(object.getType())) menu(labels, actions, "线宽", () -> styleSlider(false));
        menu(labels, actions, "锁定", () -> transform(objectId, Collections.singletonMap(LOCKED, true)));
        menu(labels, actions, "删除", () -> erase(objectId));
        choices("对象选项", labels.toArray(new String[0]), i -> actions.get(i).run());
    }

    private static void menu(List<String> labels, List<Runnable> actions, String label, Runnable action) {
        labels.add(label);
        actions.add(action);
    }

    private void moveLayer(BoardObject object, boolean top) {
        List<BoardObject> objects = model.state.getValue().getVisibleObjects();
        BoardObject edge = objects.get(top ? objects.size() - 1 : 0);
        if (object == edge) return;
        int layer = ObjectScene.value(edge, Z_ORDER, 0);
        transform(object.getObjectId(), Collections.singletonMap(Z_ORDER, layer + (top ? 1 : -1)));
    }

    private void paste() {
        if (clipboard == null) { toast("请先复制对象"); return; }
        Map<ObjectProperty<?>, Object> values = new HashMap<>(clipboard.values);
        Position from = (Position) values.get(POSITION);
        values.put(POSITION, new Position(Math.min(WORLD_LIMIT, from.getX() + 24),
                Math.min(WORLD_LIMIT, from.getY() + 24)));
        values.put(LOCKED, false);
        createObject(Edit.create(clipboard.type, values), true);
    }

    private void choices(String name, String[] items, java.util.function.IntConsumer select) {
        new AlertDialog.Builder(this).setTitle(name)
                .setItems(items, (dialog, which) -> select.accept(which)).show();
    }

    private void input(String label, String initial, int max, boolean multiline, java.util.function.Consumer<String> apply) {
        EditText field = new EditText(this);
        field.setSingleLine(!multiline);
        field.setMinLines(multiline ? 3 : 1);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        field.setText(initial);
        field.setSelection(initial.length());
        field.setHint(label);
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        content.addView(field);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(label).setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (ignored, which) -> apply.accept(field.getText().toString())).create();
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private void toast(String message) { runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show()); }

    @Override public void selection(BoardObject object) {
        selected = object;
        updateProperties();
    }

    @Override public void create(ObjectType type, Map<ObjectProperty<?>, Object> values) {
        if (ObjectScene.hasText(type)) {
            input(type == ObjectType.TEXT ? "添加文字" : "新便签", "", 1500, true, value -> {
                if (type == ObjectType.TEXT && value.trim().isEmpty()) return;
                values.put(TEXT, value);
                createObject(Edit.create(type, values), true);
            });
        } else createObject(Edit.create(type, values), !ObjectScene.isPath(type));
    }

    private void createObject(Edit edit, boolean focus) {
        if (model.state.getValue() == null || Boolean.TRUE.equals(model.busy.getValue())) return;
        if (focus) selectAfterSave = edit.id;
        model.edit(edit);
    }

    @Override public void transform(String objectId, Map<ObjectProperty<?>, ?> values) {
        if (!values.isEmpty()) model.edit(new Edit(objectId, null, values));
    }

    @Override public void erase(String objectId) { model.edit(FreeBoardModel.visibility(objectId, false)); }
    @Override public void zoom(int percent) { if (zoom != null) zoom.setText(percent + "%"); }
}
