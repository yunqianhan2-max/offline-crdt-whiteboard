package cn.edu.btbu.whiteboard.ui;

import cn.edu.btbu.whiteboard.R;

import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectBoardState;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;

final class OnlineRoomEditor implements OnlineRoomChrome.Host, RoomObjectLayer.Host {
    private final LocalBoardActivity activity;
    private final ActivityLocalBoardBinding binding;
    private final LocalBoardModel ink;
    private final String code;
    private final RoomPresenceSession presence;
    private final SharedRoomObjects shared;
    private final RoomObjectLayer objects;
    private final OnlineRoomChrome chrome;
    private String page;
    private BoardObject selected;
    private List<RoomPresenceSession.Member> members = Collections.emptyList();

    OnlineRoomEditor(LocalBoardActivity activity, ActivityLocalBoardBinding binding, LocalBoardModel ink,
                     String room, String code, String page, String title, boolean browsing,
                     int color, int width, boolean pixel, int diameter, Bundle saved) {
        this.activity = activity;
        this.binding = binding;
        this.ink = ink;
        this.code = code;
        this.page = page;
        WhiteboardApp app = WhiteboardApp.from(activity);
        UserProfile profile = UserProfile.read(activity);
        presence = new RoomPresenceSession(app, room, page, profile, this::roster);
        shared = new SharedRoomObjects(app, room, new SharedRoomObjects.Listener() {
            @Override public void objects(ObjectBoardState state) {
                objects.show(state);
                refreshHistory();
            }
            @Override public void sync(SharedRoomObjects.Link link, int pending) { chrome.objects(link, pending); }
            @Override public void editFailed() {
                Toast.makeText(activity, activity.getString(R.string.object_save_failed), Toast.LENGTH_SHORT).show();
            }
        });
        objects = new RoomObjectLayer(shared, this);
        chrome = new OnlineRoomChrome(activity, binding.onlineHeader, binding.roomStage, binding.onlineFooter,
                code, presence.self, profile, color, width, this);
        chrome.title(title);
        chrome.eraser(pixel, diameter);
        binding.legacyHeader.setVisibility(View.GONE);
        binding.legacyActions.setVisibility(View.GONE);
        binding.legacyTools.setVisibility(View.GONE);
        binding.onlineHeader.setVisibility(View.VISIBLE);
        binding.onlineFooter.setVisibility(View.VISIBLE);
        binding.getRoot().setBackgroundColor(chrome.background());
        binding.viewport.setBackgroundColor(chrome.background());
        binding.inkView.configureRoomCanvas(chrome.night(), objects, presence);
        FrameLayout.LayoutParams info = (FrameLayout.LayoutParams) binding.submitBanner.getLayoutParams();
        info.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        info.topMargin = (int) (8 * activity.getResources().getDisplayMetrics().density);
        binding.submitBanner.setLayoutParams(info);
        binding.submitBanner.setBackgroundColor(chrome.background());
        binding.submitStatus.setTextColor(activity.getColor(cn.edu.btbu.whiteboard.R.color.board_error));
        binding.viewport.onZoom(chrome::zoom);
        binding.viewport.post(binding.viewport::requestLayout);
        OnlineRoomChrome.Tool initial = browsing ? OnlineRoomChrome.Tool.PAN : OnlineRoomChrome.Tool.PEN;
        if (saved != null) {
            String stored = saved.getString("roomTool");
            if (stored != null) initial = OnlineRoomChrome.Tool.valueOf(stored);
        }
        chrome.choose(initial);
        shared.selectPage(page);
    }

    void refreshSharedObjects() { shared.retry(); }

    void upload(Integer percent) { chrome.upload(percent); }
    void background(boolean loading) { chrome.background(loading); }

    void title(String name) { chrome.title(name); }
    void start() { presence.start(); shared.start(); }

    void stop() {
        presence.stop();
        shared.stop();
        chrome.close();
    }

    void close() { stop(); shared.close(); }
    void save(Bundle out) { out.putString("roomTool", chrome.active().name()); }

    void selectPage(String next) {
        if (next.equals(page)) return;
        page = next;
        presence.page(next);
        objects.clearPage();
        shared.selectPage(next);
        showRemote();
    }

    void connection(RoomUiState state) {
        chrome.ink(state);
        showRemote();
    }

    private void roster(List<RoomPresenceSession.Member> values) {
        members = values;
        chrome.roster(presence.isAvailable(), members);
        showRemote();
    }

    private void showRemote() {
        // Presence has its own live socket. An ink reconnect does not invalidate members still speaking.
        binding.inkView.showMembers(page, presence.isAvailable() ? members : Collections.emptyList());
    }

    void refreshHistory() {
        var snapshot = ink.observeBoard().getValue();
        boolean busy = Boolean.TRUE.equals(ink.observeSubmitting().getValue());
        boolean undo = !busy && snapshot != null && snapshot.initialized() && snapshot.lastOwnStrokeId() != null;
        chrome.history(objects.canUndo() || undo, objects.canRedo() || !busy && ink.canRedoInk());
    }

    @Override public void tool(OnlineRoomChrome.Tool tool, ObjectType shape) {
        binding.inkView.cancelGesture();
        switch (tool) {
            case PEN:
            case ERASE:
            case PAN:
                objects.tool(false, null);
                break;
            case SELECT:
                objects.tool(true, null);
                break;
            case NOTE:
                objects.tool(true, ObjectType.STICKY_NOTE);
                break;
            case SHAPE:
                objects.tool(true, shape);
                break;
            case TEXT:
                objects.tool(true, ObjectType.TEXT);
                break;
        }
        activity.onlineTool(tool == OnlineRoomChrome.Tool.PAN, tool == OnlineRoomChrome.Tool.ERASE);
        refreshHistory();
    }

    @Override public void color(int value) {
        switch (chrome.active()) {
            case PEN: activity.onlinePenColor(value); break;
            case NOTE: objects.noteColor = value; break;
            case SHAPE: objects.shapeColor = value; break;
            case TEXT: objects.textColor = value; break;
            default: break;
        }
    }

    @Override public void width(int value) {
        if (chrome.active() == OnlineRoomChrome.Tool.TEXT) objects.fontSize = value;
        else activity.onlinePenWidth(value);
    }

    void paintSettings(int color, int width, boolean pixel, int diameter) {
        chrome.pen(color, width);
        chrome.eraser(pixel, diameter);
    }

    @Override public void eraserDiameter(int diameter) { activity.onlineEraser(diameter, false); }
    @Override public void eraserKind() { activity.onlineEraser(0, true); }

    @Override public void history(boolean redo) {
        OnlineRoomChrome.Tool active = chrome.active();
        boolean preferInk = active == OnlineRoomChrome.Tool.PEN || active == OnlineRoomChrome.Tool.ERASE;
        if (redo) {
            if (objects.canRedo() && (!preferInk || !ink.canRedoInk())) objects.redo();
            else ink.redoStroke();
        } else {
            var snapshot = ink.observeBoard().getValue();
            boolean inkCanUndo = snapshot != null && snapshot.lastOwnStrokeId() != null;
            if (objects.canUndo() && (!preferInk || !inkCanUndo)) objects.undo();
            else ink.undoLastStroke();
        }
        refreshHistory();
    }

    @Override public void zoom(int action) {
        if (action == 2) binding.viewport.resetView();
        else binding.viewport.zoomBy(action == 0 ? 1.25f : 0.8f);
    }

    @Override public void editText() { objects.editText(); }

    @Override public void objectMenu() {
        if (selected == null) return;
        boolean locked = ObjectScene.value(selected, ObjectProperty.LOCKED, false);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        item(labels, actions, activity.getString(R.string.copy), objects::copy);
        item(labels, actions, locked ? activity.getString(R.string.unlock) : activity.getString(R.string.lock), objects::toggleLock);
        if (!locked) {
            item(labels, actions, activity.getString(R.string.duplicate), () -> { objects.copy(); objects.paste(); });
            item(labels, actions, activity.getString(R.string.bring_to_front), () -> objects.layer(true));
            item(labels, actions, activity.getString(R.string.send_to_back), () -> objects.layer(false));
            item(labels, actions, activity.getString(R.string.delete), objects::remove);
        }
        menu(activity.getString(R.string.object_actions), labels, actions);
    }

    @Override public void more() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        item(labels, actions, activity.getString(R.string.pan), () -> chrome.choose(OnlineRoomChrome.Tool.PAN));
        item(labels, actions, activity.getString(R.string.switch_page), activity::onlinePages);
        item(labels, actions, activity.getString(R.string.add_shared_blank_page), () -> binding.addBlankPage.performClick());
        if (objects.canPaste()) item(labels, actions, activity.getString(R.string.paste_object), objects::paste);
        item(labels, actions, activity.getString(R.string.import_image_pdf), () -> binding.addFile.performClick());
        if (binding.export.isEnabled()) item(labels, actions, activity.getString(R.string.export_file), () -> binding.export.performClick());
        item(labels, actions, activity.getString(R.string.rename_board), this::rename);
        item(labels, actions, activity.getString(R.string.copy_summary), () -> binding.copySummary.performClick());
        menu(activity.getString(R.string.board_tools), labels, actions);
    }

    private static void item(List<String> labels, List<Runnable> actions, String text, Runnable action) {
        labels.add(text);
        actions.add(action);
    }

    private void menu(String title, List<String> labels, List<Runnable> actions) {
        new AlertDialog.Builder(activity).setTitle(title)
                .setItems(labels.toArray(new String[0]), (dialog, index) -> actions.get(index).run()).show();
    }

    @Override public void retry() { ink.reconnect(); shared.retry(); }
    @Override public void back() { activity.getOnBackPressedDispatcher().onBackPressed(); }
    @Override public void rename() { binding.rename.performClick(); }
    @Override public void copyCode() { binding.copyRoomCode.performClick(); }
    @Override public void share() { RoomActivity.shareRoom(activity, code); }

    @Override public void text(String initial, String title, Consumer<String> accept) {
        EditText input = new EditText(activity);
        input.setHint(activity.getString(R.string.enter_content));
        input.setMinLines(3);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
        input.setText(initial);
        LinearLayout wrap = new LinearLayout(activity);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(18 * activity.getResources().getDisplayMetrics().density);
        wrap.setPadding(padding, 0, padding, 0);
        wrap.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setView(wrap)
                .setPositiveButton(activity.getString(R.string.save), (ignored, which) -> accept.accept(input.getText().toString()))
                .setNegativeButton(activity.getString(android.R.string.cancel), null).create();
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    @Override public void selected(BoardObject object) {
        selected = object;
        presence.selection(object == null ? null : object.getObjectId());
        chrome.selection(object);
        refreshHistory();
    }

    @Override public void invalidate() { binding.inkView.invalidate(); }
}
