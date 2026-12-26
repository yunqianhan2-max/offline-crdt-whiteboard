package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.os.Bundle;
import android.net.Uri;
import android.widget.HorizontalScrollView;

import cn.edu.btbu.whiteboard.R;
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
import androidx.core.os.BundleCompat;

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
    private HorizontalScrollView propertyBar;
    private TextView notice;
    private final Runnable hideNotice = () -> notice.setVisibility(View.GONE);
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
    private boolean exportDark;
    private Uri pendingExport;
    private String exportObjectId;
    private RectF exportArea;
    private final ActivityResultLauncher<String> savePng = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("image/png"), uri -> {
                pendingExport = uri;
                exportWhenReady();
            });

    private void exportWhenReady() {
        if (pendingExport == null || model == null || model.state.getValue() == null) return;
        Uri destination = pendingExport;
        pendingExport = null;
        List<BoardObject> content = exportContent();
        RectF area = exportMode == 1 ? exportArea : ObjectScene.bounds(content);
        if (content.isEmpty() || area == null || area.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.export_empty, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        boolean dark = exportDark;
        EXPORTS.execute(() -> {
            Bitmap bitmap = null;
            try (OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                float ratio = area.width() / area.height();
                int width = Math.max(96, Math.round(1600 * Math.min(1, ratio)));
                int height = Math.max(96, Math.round(1600 * Math.min(1, 1 / ratio)));
                bitmap = FreeCanvasView.render(content, area, width, height, false, dark);
                if (output == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("Cannot write PNG");
                }
                runOnUiThread(() -> showNotice(getString(R.string.export_png_done)));
            } catch (IOException | RuntimeException failure) {
                runOnUiThread(() -> showNotice(getString(R.string.export_png_failed)));
            } finally {
                if (bitmap != null) bitmap.recycle();
            }
        });
    }

    private List<BoardObject> exportContent() {
        List<BoardObject> objects = model.state.getValue().getVisibleObjects();
        if (exportMode == 0) return objects;
        List<BoardObject> content = new ArrayList<>();
        for (BoardObject object : objects) {
            if (exportMode == 2 ? object.getObjectId().equals(exportObjectId)
                    : exportArea != null && RectF.intersects(exportArea, ObjectScene.paddedBounds(object))) content.add(object);
        }
        return content;
    }

    private void showNotice(String text) {
        if (isFinishing() || isDestroyed()) return;
        notice.setText(text);
        notice.setVisibility(View.VISIBLE);
        notice.removeCallbacks(hideNotice);
        notice.postDelayed(hideNotice, 2500);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        id = getIntent().getStringExtra(EXTRA_ID);
        if (id == null) { finish(); return; }
        if (saved != null) {
            exportMode = saved.getInt("exportMode");
            exportDark = saved.getBoolean("exportDark");
            String destination = saved.getString("pendingExport");
            if (destination != null) pendingExport = Uri.parse(destination);
            exportObjectId = saved.getString("exportObjectId");
            exportArea = BundleCompat.getParcelable(saved, "exportArea", RectF.class);
        }
        ui = new BoardChrome(this);
        penColor = ui.dark ? ObjectScene.NIGHT_INK : ObjectScene.INK;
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
            if (pendingExport != null) exportWhenReady();
        });
        model.busy.observe(this, saving -> refresh());
        model.error.observe(this, error -> refresh());
        model.open(id);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("exportMode", exportMode);
        out.putBoolean("exportDark", exportDark);
        if (pendingExport != null) out.putString("pendingExport", pendingExport.toString());
        out.putString("exportObjectId", exportObjectId);
        out.putParcelable("exportArea", exportArea);
        super.onSaveInstanceState(out);
    }

    private void build() {
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.base);
        root.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(12));
        setContentView(root);

        LinearLayout header = ui.row();
        View back = ui.tool("back", getString(R.string.back), this::finish);
        header.addView(back, new LinearLayout.LayoutParams(ui.dp(48), -2));
        LinearLayout name = ui.column();
        name.setPadding(ui.dp(12), 0, 0, 0);
        title = ui.label(getString(R.string.free_board), 19, ui.text, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setMinHeight(ui.dp(48));
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_edit, 0);
        title.setCompoundDrawablePadding(ui.dp(8));
        ui.clickable(title, ui.base, 12, this::rename);
        status = ui.label(getString(R.string.free_opening), 12, ui.muted, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        name.addView(title);
        name.addView(status);
        header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(ui.tool("more", getString(R.string.board), this::showBoardMenu),
                new LinearLayout.LayoutParams(ui.dp(50), -2));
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
        undo = ui.tool("undo", getString(R.string.undo), model::undo);
        redo = ui.tool("redo", getString(R.string.redo), model::redo);
        history.addView(undo, new LinearLayout.LayoutParams(ui.dp(48), -2));
        history.addView(redo, new LinearLayout.LayoutParams(ui.dp(48), -2));
        FrameLayout.LayoutParams historyPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        historyPosition.setMargins(ui.dp(8), ui.dp(12), 0, 0);
        stage.addView(history, historyPosition);
        zoom = ui.action("100%", this::showZoom);
        FrameLayout.LayoutParams zoomPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        zoomPosition.bottomMargin = ui.dp(8);
        zoomPosition.setMarginStart(ui.dp(8));
        stage.addView(zoom, zoomPosition);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        properties = ui.row();
        properties.setGravity(Gravity.CENTER);
        properties.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        propertyBar = ui.scrollRow(properties);
        ui.surface(propertyBar, ui.card, 16, 3);
        propertyBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams floating = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        floating.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(8));
        stage.addView(propertyBar, floating);
        propertyBar.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (propertyBar.getVisibility() == View.VISIBLE) zoom.setTranslationY(-propertyBar.getHeight());
        });

        notice = ui.label("", 14, ui.text, true);
        notice.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        notice.setVisibility(View.GONE);
        ui.surface(notice, ui.tint, 12, 4);
        FrameLayout.LayoutParams noticePosition = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        noticePosition.topMargin = ui.dp(70);
        stage.addView(notice, noticePosition);

        toolbar = ui.row();
        toolbar.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        ui.surface(toolbar, ui.card, 18, 5);
        addTool("select", getString(R.string.select), () -> useTool(null, false));
        addTool("pen", getString(R.string.pen), () -> useTool(ObjectType.STROKE, false));
        addTool("note", getString(R.string.note), () -> useTool(ObjectType.STICKY_NOTE, false));
        addTool("shape", getString(R.string.shape), this::showShapes);
        addTool("text", getString(R.string.text_tool), () -> useTool(ObjectType.TEXT, false));
        addTool("more", getString(R.string.tools), this::showTools);
        HorizontalScrollView toolScroll = ui.scrollRow(toolbar);
        root.addView(toolScroll);
        BoardChrome.insets(this, root, header, toolScroll);
        useTool(null, false);
    }

    private void addTool(String glyph, String label, Runnable click) {
        toolbar.addView(ui.tool(glyph, label, click), new LinearLayout.LayoutParams(ui.dp(48), -2, 1));
    }

    private void refresh() {
        boolean busy = Boolean.TRUE.equals(model.busy.getValue());
        canvas.setEditing(model.state.getValue() != null && !busy);
        setEnabled(undo, !busy && model.canUndo());
        setEnabled(redo, !busy && model.canRedo());
        String error = model.error.getValue();
        if (error != null) {
            status.setText(error);
            status.setTextColor(ui.error);
            status.setMinHeight(ui.dp(48));
            status.setPadding(ui.dp(8), 0, ui.dp(8), 0);
            status.setGravity(Gravity.CENTER_VERTICAL);
            ui.clickable(status, ui.errorTint, 12, model::retry);
        } else {
            status.setText(model.state.getValue() == null ? getString(R.string.free_opening)
                    : busy ? getString(R.string.free_saving) : getString(R.string.free_saved));
            status.setTextColor(ui.muted);
            status.setMinHeight(0);
            status.setPadding(0, 0, 0, 0);
            status.setBackground(null);
            status.setOnClickListener(null);
            status.setClickable(false);
            status.setFocusable(false);
        }
    }

    private void setEnabled(View tool, boolean enabled) {
        tool.setEnabled(enabled);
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
            if (!locked && ObjectScene.hasText(selected.getType())) addProperty(getString(R.string.edit_text), this::editText);
            if (!locked) addProperty(getString(R.string.color), this::showColors);
            addProperty(getString(R.string.object_options), this::showObjectMenu);
        } else if (tool == ObjectType.TEXT) {
            addProperty(getString(R.string.text_color), this::showColors);
            addProperty(getString(R.string.font_size), () -> styleSlider(true));
        } else if (tool != null) {
            addProperty(getString(R.string.color), this::showColors);
            if (ObjectScene.isPath(tool)) addProperty(getString(R.string.pen_width), () -> styleSlider(false));
        }
        boolean show = properties.getChildCount() > 0;
        if (show && propertyBar.getVisibility() != View.VISIBLE) {
            propertyBar.setVisibility(View.VISIBLE);
            propertyBar.setAlpha(0);
            propertyBar.setTranslationY(ui.dp(8));
            propertyBar.animate().alpha(1).translationY(0).setDuration(150).start();
        } else if (!show) {
            propertyBar.animate().cancel();
            propertyBar.setVisibility(View.GONE);
            zoom.setTranslationY(0);
        }
    }

    private void addProperty(String name, Runnable click) {
        TextView view = ui.action(name, click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginEnd(ui.dp(4));
        properties.addView(view, params);
    }

    private void showShapes() {
        ObjectType[] shapes = {ObjectType.RECTANGLE, ObjectType.ELLIPSE, ObjectType.TRIANGLE, ObjectType.DIAMOND};
        choices(getString(R.string.shape), new String[]{getString(R.string.rectangle), getString(R.string.ellipse), getString(R.string.triangle), getString(R.string.diamond)}, index -> useTool(shapes[index], false));
    }

    private void showTools() {
        choices(getString(R.string.tools), new String[]{getString(R.string.eraser), getString(R.string.highlight), getString(R.string.line), getString(R.string.arrow), getString(R.string.elbow), getString(R.string.paste_object)}, i -> {
            if (i == 0) useTool(null, true);
            else if (i == 5) paste();
            else {
                ObjectType[] types = {ObjectType.HIGHLIGHT, ObjectType.LINE, ObjectType.ARROW, ObjectType.ELBOW};
                useTool(types[i - 1], false);
            }
        });
    }

    private void showZoom() {
        choices(getString(R.string.view_angle), new String[]{getString(R.string.zoom_in), getString(R.string.zoom_out), getString(R.string.zoom_reset), getString(R.string.zoom_fit)}, i -> {
            if (i == 0) canvas.zoomBy(1.3f);
            else if (i == 1) canvas.zoomBy(1 / 1.3f);
            else if (i == 2) canvas.resetView();
            else canvas.fitView();
        });
    }

    private void showBoardMenu() {
        if (model.state.getValue() == null) {
            choices(getString(R.string.free_open), new String[]{getString(R.string.retry)}, i -> model.retry());
            return;
        }
        choices(getString(R.string.board_settings), new String[]{getString(R.string.rename), getString(R.string.background), canvas.hasMiniMap() ? getString(R.string.hide_minimap) : getString(R.string.show_minimap),
                getString(R.string.export_png)}, i -> {
            if (i == 0) rename();
            else if (i == 1) choices(getString(R.string.canvas_background), new String[]{getString(R.string.dots), getString(R.string.grid), getString(R.string.solid)}, grid -> {
                canvas.setGrid(grid);
                settings.edit().putInt("grid:" + id, grid).apply();
            });
            else if (i == 2) {
                boolean show = !canvas.hasMiniMap();
                canvas.setMiniMap(show);
                settings.edit().putBoolean("minimap:" + id, show).apply();
            } else {
                String[] ranges = selected == null ? new String[]{getString(R.string.all_content), getString(R.string.current_viewport)}
                        : new String[]{getString(R.string.all_content), getString(R.string.current_viewport), getString(R.string.selected_object)};
                String selectedId = selected == null ? null : selected.getObjectId();
                choices(getString(R.string.export_range), ranges, range -> {
                    exportMode = range;
                    exportArea = range == 1 ? canvas.exportViewport() : null;
                    exportObjectId = range == 2 ? selectedId : null;
                    if (exportContent().isEmpty()) {
                        android.widget.Toast.makeText(this, R.string.export_empty, android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    choices(getString(R.string.export_paper), new String[]{getString(R.string.light_paper), getString(R.string.current_theme)}, paper -> {
                        exportDark = paper == 1 && ui.dark;
                        savePng.launch("CoBoard.png");
                    });
                });
            }
        });
    }

    private void rename() {
        if (model.title.getValue() == null) return;
        input(getString(R.string.board_name), model.title.getValue(), 80, false, value -> {
            String name = value.trim();
            if (!name.isEmpty()) model.rename(name);
        });
    }

    private void editText() {
        BoardObject object = selected;
        if (object == null) return;
        input(getString(R.string.edit_text), ObjectScene.value(object, TEXT, ""), 1500, true,
                value -> transform(object.getObjectId(), Collections.singletonMap(TEXT, value)));
    }

    private void showColors() {
        String[] names = {getString(R.string.soft_yellow), getString(R.string.light_pink), getString(R.string.lavender), getString(R.string.mint), getString(R.string.sky_blue), getString(R.string.dark_ink), getString(R.string.white)};
        LinearLayout swatches = ui.row();
        swatches.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(12));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(getString(R.string.color)).setView(ui.scrollRow(swatches))
                .setNegativeButton(getString(android.R.string.cancel), null).create();
        for (int i = 0; i < names.length; i++) {
            int color = i == names.length - 1 ? Color.WHITE : ObjectScene.COLORS[i];
            View swatch = new View(this);
            swatch.setContentDescription(names[i]);
            ui.clickable(swatch, color, 22, () -> {
                setColor(color);
                dialog.dismiss();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48));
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
        slider.setContentDescription(font ? getString(R.string.font_size) : getString(R.string.pen_width));
        new AlertDialog.Builder(this).setTitle(font ? getString(R.string.font_size) : getString(R.string.pen_width)).setView(slider)
                .setNegativeButton(getString(android.R.string.cancel), null).setPositiveButton(getString(R.string.apply), (dialog, which) -> {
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
            choices(getString(R.string.object_options), new String[]{getString(R.string.unlock), getString(R.string.copy)}, i -> {
                if (i == 0) transform(objectId, Collections.singletonMap(LOCKED, false));
                else clipboard = Edit.copy(object);
            });
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        menu(labels, actions, getString(R.string.copy), () -> {
            clipboard = Edit.copy(object);
            toast(getString(R.string.copied_object));
        });
        menu(labels, actions, getString(R.string.duplicate), () -> { clipboard = Edit.copy(object); paste(); });
        menu(labels, actions, getString(R.string.bring_to_front), () -> moveLayer(object, true));
        menu(labels, actions, getString(R.string.send_to_back), () -> moveLayer(object, false));
        menu(labels, actions, getString(R.string.rotate_15), () -> transform(objectId,
                Collections.singletonMap(ROTATION, (ObjectScene.value(object, ROTATION, 0f) + 15f) % 360)));
        if (ObjectScene.hasText(object.getType())) menu(labels, actions, getString(R.string.font_size), () -> styleSlider(true));
        if (ObjectScene.isPath(object.getType())) menu(labels, actions, getString(R.string.pen_width), () -> styleSlider(false));
        menu(labels, actions, getString(R.string.lock), () -> transform(objectId, Collections.singletonMap(LOCKED, true)));
        menu(labels, actions, getString(R.string.delete), () -> erase(objectId));
        choices(getString(R.string.object_options), labels.toArray(new String[0]), i -> actions.get(i).run());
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
        if (clipboard == null) { toast(getString(R.string.copy_object_first)); return; }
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
                .setNegativeButton(getString(android.R.string.cancel), null)
                .setPositiveButton(getString(R.string.save), (ignored, which) -> apply.accept(field.getText().toString())).create();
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
            input(type == ObjectType.TEXT ? getString(R.string.add_text) : getString(R.string.new_note), "", 1500, true, value -> {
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
    @Override public void zoom(int percent) { if (zoom != null) zoom.setText(getString(R.string.zoom_percent, percent)); }
}
