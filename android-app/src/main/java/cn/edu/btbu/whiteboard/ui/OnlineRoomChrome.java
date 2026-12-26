package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.HorizontalScrollView;
import android.widget.ProgressBar;

import cn.edu.btbu.whiteboard.R;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntConsumer;

import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;

final class OnlineRoomChrome {
    enum Tool { SELECT, PEN, ERASE, NOTE, SHAPE, TEXT, PAN }
    interface Host {
        void tool(Tool tool, ObjectType shape);
        void color(int color);
        void width(int width);
        void eraserDiameter(int size);
        void eraserKind();
        void history(boolean redo);
        void zoom(int action);
        void objectMenu();
        void editText();
        void more();
        void retry();
        void back();
        void rename();
        void copyCode();
        void share();
    }

    private static final int[] PEN_COLORS = {0xff302b40, 0xffe17683, 0xffe7bf57, 0xff48a991, 0xff527fce, 0xff7766c9};
    private final LocalBoardActivity activity;
    private final BoardChrome ui;
    private final Host host;
    private final String code, self;
    private final UserProfile profile;
    private final TextView title, status, zoom;
    private final ProgressBar uploadProgress;
    private Integer uploadPercent;
    private boolean loadingBackground;
    private final LinearLayout avatars, tools, properties;
    private final HorizontalScrollView propertyBar;
    private final View undo, redo;
    private Tool tool = Tool.PEN;
    private ObjectType shape = ObjectType.RECTANGLE;
    private RoomMemberSheet memberSheet;
    private List<RoomPresenceSession.Member> peers = Collections.emptyList();
    private BoardObject selected;
    private RoomUiState ink;
    private SharedRoomObjects.Link objectLink = SharedRoomObjects.Link.CONNECTING;
    private int objectPending, penColor, penWidth, eraserDiameter = 36, noteColor = RoomObjectLayer.NOTE_COLORS[0];
    private int shapeColor = 0xffdad0fb, textColor = ObjectScene.INK;
    private boolean online, pixel, failedStatus;

    OnlineRoomChrome(LocalBoardActivity activity, LinearLayout header, FrameLayout stage, LinearLayout footer,
                     String code, String self, UserProfile profile, int penColor, int penWidth, Host host) {
        this.activity = activity;
        this.code = code;
        this.self = self;
        this.profile = profile;
        this.penColor = penColor;
        this.penWidth = penWidth;
        this.host = host;
        ui = new BoardChrome(activity);
        header.setPadding(ui.dp(4), 0, ui.dp(6), 0);
        header.addView(ui.tool("back", activity.getString(R.string.back), host::back), size(48, -2));
        LinearLayout label = ui.column();
        label.setGravity(Gravity.CENTER_VERTICAL);
        title = ui.label("", 18, ui.text, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setMinHeight(ui.dp(48));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_edit, 0);
        title.setCompoundDrawablePadding(ui.dp(4));
        ui.clickable(title, ui.base, 12, host::rename);
        label.addView(title);
        status = ui.label("正在连接", 11, ui.muted, true);
        status.setMaxLines(2);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setMinHeight(ui.dp(48));
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        ui.clickable(status, ui.base, 10, this::statusDetails);
        label.addView(status);
        uploadProgress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        uploadProgress.setMax(100);
        uploadProgress.setVisibility(View.GONE);
        label.addView(uploadProgress, new LinearLayout.LayoutParams(-1, ui.dp(4)));
        header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        avatars = ui.row();
        avatars.setMinimumWidth(ui.dp(48));
        avatars.setGravity(Gravity.CENTER);
        ui.clickable(avatars, ui.card, 14, this::members);
        header.addView(avatars, new LinearLayout.LayoutParams(-2, -2));
        header.addView(ui.tool("invite", activity.getString(R.string.invite), this::members), size(48, -2));
        roster(false, Collections.emptyList());

        LinearLayout history = ui.row();
        ui.surface(history, ui.card, 14, 3);
        undo = ui.tool("undo", activity.getString(R.string.undo), () -> host.history(false));
        redo = ui.tool("redo", activity.getString(R.string.redo), () -> host.history(true));
        history.addView(undo, size(48, -2));
        history.addView(redo, size(48, -2));
        FrameLayout.LayoutParams undoLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        undoLayout.setMarginEnd(ui.dp(10));
        undoLayout.bottomMargin = ui.dp(9);
        stage.addView(history, undoLayout);
        zoom = ui.action("100% ▾", this::zoomMenu);
        ui.clickable(zoom, ui.card, 14, this::zoomMenu);
        zoom.setElevation(ui.dp(3));
        FrameLayout.LayoutParams zoomLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        zoomLayout.setMarginStart(ui.dp(10));
        zoomLayout.bottomMargin = ui.dp(9);
        stage.addView(zoom, zoomLayout);

        footer.setPadding(ui.dp(9), ui.dp(3), ui.dp(9), ui.dp(7));
        properties = ui.row();
        ui.surface(properties, ui.card, 16, 2);
        LinearLayout.LayoutParams propertyLayout = new LinearLayout.LayoutParams(-1, -2);
        propertyLayout.bottomMargin = ui.dp(5);
        propertyBar = ui.scrollRow(properties);
        footer.addView(propertyBar, propertyLayout);
        tools = ui.row();
        ui.surface(tools, ui.card, 20, 4);
        tools.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
        footer.addView(ui.scrollRow(tools), new LinearLayout.LayoutParams(-1, -2));
        controls("select", activity.getString(R.string.select), () -> choose(Tool.SELECT));
        controls("pen", activity.getString(R.string.pen), () -> choose(Tool.PEN));
        controls("eraser", activity.getString(R.string.eraser_short), () -> choose(Tool.ERASE));
        controls("note", activity.getString(R.string.note), () -> choose(Tool.NOTE));
        controls("shape", activity.getString(R.string.shape), () -> choose(Tool.SHAPE));
        controls("text", activity.getString(R.string.text_tool), () -> choose(Tool.TEXT));
        controls("more", activity.getString(R.string.more), host::more);
        updateTool();
        renderStatus();
    }

    boolean night() { return ui.dark; }
    int background() { return ui.base; }
    void title(String name) { title.setText(name); }
    void zoom(int percent) { zoom.setText(activity.getString(R.string.zoom_percent_menu, percent)); }
    Tool active() { return tool; }
    ObjectType shape() { return shape; }
    void close() { if (memberSheet != null) memberSheet.close(); }

    void choose(Tool next) {
        tool = next;
        host.tool(next, shape);
        updateTool();
    }

    void selection(BoardObject object) {
        if (selected == object) return;
        selected = object;
        updateProperties();
    }

    void pen(int color, int width) {
        penColor = color;
        penWidth = width;
        if (tool == Tool.PEN) updateProperties();
    }

    void eraser(boolean pixel, int diameter) {
        this.pixel = pixel;
        eraserDiameter = diameter;
        if (tool == Tool.ERASE) updateProperties();
    }

    void history(boolean hasUndo, boolean hasRedo) {
        undo.setEnabled(hasUndo);
        redo.setEnabled(hasRedo);
    }

    void ink(RoomUiState value) { ink = value; renderStatus(); }

    void objects(SharedRoomObjects.Link value, int pending) {
        objectLink = value;
        objectPending = pending;
        renderStatus();
    }

    void roster(boolean available, List<RoomPresenceSession.Member> members) {
        online = available;
        peers = members;
        avatars.removeAllViews();
        TextView me = ui.avatar(UserProfile.icon(profile.avatar()), online ? RemoteCursorOverlay.color(self) : ui.muted);
        avatars.addView(me, size(27, 27));
        for (int i = 0; i < Math.min(peers.size(), 2); i++) {
            var peer = peers.get(i).state();
            LinearLayout.LayoutParams params = size(27, 27);
            params.setMarginStart(ui.dp(-4));
            avatars.addView(ui.avatar(UserProfile.icon(peer.avatar), RemoteCursorOverlay.color(peer.id)), params);
        }
        if (peers.size() > 2) {
            TextView extra = ui.label("+" + (peers.size() - 2), 10, ui.accent, true);
            extra.setGravity(Gravity.CENTER);
            avatars.addView(extra, size(19, 27));
        }
        avatars.setContentDescription(online ? activity.getString(R.string.member_roster_online, peers.size() + 1) : activity.getString(R.string.member_roster));
        if (memberSheet != null && memberSheet.showing()) memberSheet.update(online, peers);
    }


    private int waiting() { return objectPending + (ink == null ? 0 : ink.pendingCount()); }

    void upload(Integer percent) {
        uploadPercent = percent;
        uploadProgress.setVisibility(percent == null ? View.GONE : View.VISIBLE);
        if (percent != null) {
            uploadProgress.setIndeterminate(percent < 0);
            if (percent >= 0) uploadProgress.setProgress(percent);
        }
        renderStatus();
    }

    void background(boolean loading) {
        loadingBackground = loading;
        renderStatus();
    }

    private int failedDrafts() { return ink == null ? 0 : ink.failedDraftCount(); }

    private void renderStatus() {
        ConnectionState state = ink == null ? ConnectionState.CONNECTING : ink.connectionState();
        int color = ui.accent;
        String label;
        if (failedDrafts() > 0) {
            label = activity.getString(R.string.failed_drafts_count, failedDrafts());
            color = ui.error;
        } else if (uploadPercent != null) {
            label = uploadText();
        } else if (state == ConnectionState.ERROR || objectLink == SharedRoomObjects.Link.ERROR) {
            label = activity.getString(R.string.sync_error);
            color = ui.error;
        } else if (state == ConnectionState.OFFLINE || objectLink == SharedRoomObjects.Link.OFFLINE) {
            label = waiting() > 0 ? activity.getString(R.string.sync_offline_pending, waiting())
                    : activity.getString(R.string.room_offline);
            color = ui.warning;
        } else if (state == ConnectionState.CONNECTING) {
            label = activity.getString(R.string.room_connecting);
        } else if (state == ConnectionState.SYNCING || ink.pendingCount() > 0) {
            label = activity.getString(R.string.sync_ink);
        } else if (loadingBackground) {
            label = activity.getString(R.string.sync_background);
        } else if (objectLink == SharedRoomObjects.Link.UNSUPPORTED) {
            label = activity.getString(objectPending > 0 ? R.string.sync_objects_waiting : R.string.sync_ink_done);
            color = ui.warning;
        } else if (objectLink != SharedRoomObjects.Link.READY || objectPending > 0) {
            label = activity.getString(R.string.sync_objects);
        } else {
            label = activity.getString(R.string.sync_done);
            color = ui.success;
        }
        if (!label.contentEquals(status.getText())) status.setText(label);
        status.setTextColor(color);
        boolean failed = failedDrafts() > 0;
        if (failedStatus != failed) {
            failedStatus = failed;
            ui.clickable(status, failed ? ui.errorTint : ui.base, 10, this::statusDetails);
        }
    }

    private String uploadText() {
        return uploadPercent < 0 ? activity.getString(R.string.sync_background_preparing)
                : activity.getString(R.string.sync_background_upload, uploadPercent);
    }

    private void statusDetails() {
        if (failedDrafts() > 0) {
            activity.showFailedDrafts();
            return;
        }
        List<String> details = new ArrayList<>();
        details.add(status.getText().toString());
        details.add(activity.getString(R.string.sync_tracks, ink == null ? 0 : ink.pendingCount(), objectPending));
        if (waiting() > 0) details.add(activity.getString(R.string.sync_saved_on_device));
        if (loadingBackground && uploadPercent == null) details.add(activity.getString(R.string.sync_background));
        if (objectLink == SharedRoomObjects.Link.UNSUPPORTED) details.add(activity.getString(R.string.sync_unsupported));
        if (ink != null && ink.lastErrorMessage() != null && !ink.lastErrorMessage().isEmpty()) {
            details.add(ink.lastErrorMessage());
        }
        new AlertDialog.Builder(activity).setTitle(R.string.sync_details)
                .setMessage(android.text.TextUtils.join("\n", details))
                .setPositiveButton(R.string.sync_reconnect, (dialog, which) -> host.retry())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void members() {
        if (memberSheet != null && memberSheet.showing()) return;
        memberSheet = new RoomMemberSheet(activity, ui, profile, self, code, host::copyCode, host::share);
        memberSheet.update(online, peers);
        memberSheet.show();
    }

    private void zoomMenu() {
        new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.canvas_angle))
                .setItems(new String[]{activity.getString(R.string.zoom_in), activity.getString(R.string.zoom_out), activity.getString(R.string.zoom_reset)}, (d, index) -> host.zoom(index)).show();
    }

    private void controls(String icon, String label, Runnable action) {
        tools.addView(ui.tool(icon, label, action), new LinearLayout.LayoutParams(ui.dp(48), -2, 1));
    }

    private void updateTool() {
        int active = switch (tool) {
            case SELECT -> 0; case PEN -> 1; case ERASE -> 2; case NOTE -> 3;
            case SHAPE -> 4; case TEXT -> 5; case PAN -> 6;
        };
        for (int i = 0; i < tools.getChildCount(); i++) {
            View view = tools.getChildAt(i);
            view.setSelected(i == active);
        }
        updateProperties();
    }

    private void updateProperties() {
        properties.removeAllViews();
        propertyBar.setVisibility(View.VISIBLE);
        switch (tool) {
            case SELECT:
                if (selected == null) propertyBar.setVisibility(View.GONE);
                else {
                    if (ObjectScene.hasText(selected.getType())
                            && !ObjectScene.value(selected, cn.edu.btbu.whiteboard.core.ObjectProperty.LOCKED, false)) {
                        action(activity.getString(R.string.edit_text), host::editText);
                    }
                    action(activity.getString(R.string.object_actions), host::objectMenu);
                }
                break;
            case PEN:
                swatches(PEN_COLORS, penColor, value -> { penColor = value; host.color(value); updateProperties(); });
                action(activity.getString(R.string.width_value, penWidth), () -> amounts(activity.getString(R.string.pen_width), new int[]{2, 4, 6, 10, 16, 22}, host::width));
                break;
            case ERASE:
                action(pixel ? activity.getString(R.string.erase_pixels) : activity.getString(R.string.erase_stroke), host::eraserKind);
                action(activity.getString(R.string.diameter_value, eraserDiameter), () -> amounts(activity.getString(R.string.eraser_diameter), new int[]{16, 28, 36, 60, 90}, host::eraserDiameter));
                break;
            case NOTE:
                swatches(RoomObjectLayer.NOTE_COLORS, noteColor,
                        value -> { noteColor = value; host.color(value); updateProperties(); });
                break;
            case SHAPE:
                action(shapeName(shape), this::shapes);
                swatches(RoomObjectLayer.NOTE_COLORS, shapeColor,
                        value -> { shapeColor = value; host.color(value); updateProperties(); });
                break;
            case TEXT:
                swatches(PEN_COLORS, textColor, value -> { textColor = value; host.color(value); updateProperties(); });
                action(activity.getString(R.string.font_size), () -> amounts(activity.getString(R.string.font_size), new int[]{16, 20, 24, 32, 44, 56}, host::width));
                break;
            default: propertyBar.setVisibility(View.GONE);
        }
    }

    private void shapes() {
        ObjectType[] types = {ObjectType.RECTANGLE, ObjectType.ELLIPSE, ObjectType.TRIANGLE, ObjectType.DIAMOND,
                ObjectType.LINE, ObjectType.ARROW, ObjectType.ELBOW};
        List<String> labels = new ArrayList<>();
        for (ObjectType type : types) labels.add(shapeName(type));
        new AlertDialog.Builder(activity).setTitle(activity.getString(R.string.shape))
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    shape = types[which];
                    choose(Tool.SHAPE);
                }).show();
    }

    private String shapeName(ObjectType type) {
        return switch (type) {
            case RECTANGLE -> activity.getString(R.string.rectangle); case ELLIPSE -> activity.getString(R.string.ellipse); case TRIANGLE -> activity.getString(R.string.triangle);
            case DIAMOND -> activity.getString(R.string.diamond); case LINE -> activity.getString(R.string.line); case ARROW -> activity.getString(R.string.arrow); case ELBOW -> activity.getString(R.string.elbow);
            default -> activity.getString(R.string.shape);
        };
    }

    private void action(String text, Runnable callback) {
        TextView button = ui.action(text, callback);
        button.setTextSize(12);
        button.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        properties.addView(button, new LinearLayout.LayoutParams(-2, -2));
    }

    private void swatches(int[] colors, int selected, IntConsumer change) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER);
        for (int i = 0; i < colors.length; i++) {
            int color = colors[i];
            FrameLayout target = new FrameLayout(activity);
            target.setContentDescription(activity.getString(R.string.color_number, i + 1));
            target.setSelected(color == selected);
            ui.clickable(target, ui.card, 8, () -> change.accept(color));
            View swatch = new View(activity);
            GradientDrawable background = ui.rounded(color, 16);
            if (color == selected) background.setStroke(ui.dp(2), ui.accent);
            swatch.setBackground(background);
            target.addView(swatch, new FrameLayout.LayoutParams(ui.dp(23), ui.dp(23), Gravity.CENTER));
            row.addView(target, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        }
        properties.addView(row, new LinearLayout.LayoutParams(-2, -2));
    }

    private void amounts(String title, int[] values, IntConsumer select) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = Integer.toString(values[i]);
        new AlertDialog.Builder(activity).setTitle(title)
                .setItems(labels, (dialog, i) -> select.accept(values[i])).show();
    }

    private LinearLayout.LayoutParams size(int w, int h) {
        return new LinearLayout.LayoutParams(ui.dp(w), ui.dp(h));
    }
}
