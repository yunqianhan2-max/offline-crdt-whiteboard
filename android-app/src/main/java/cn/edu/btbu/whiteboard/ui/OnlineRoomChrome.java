package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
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
    private final LinearLayout avatars, tools, properties;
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
    private boolean online, pixel;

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
        header.addView(ui.tool("back", "返回", host::back), size(48, 52));
        LinearLayout label = ui.column();
        label.setGravity(Gravity.CENTER_VERTICAL);
        title = ui.label("", 18, ui.text, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setOnClickListener(v -> host.rename());
        label.addView(title);
        status = ui.label("正在连接", 11, ui.muted, true);
        status.setSingleLine();
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setOnClickListener(v -> statusDetails());
        label.addView(status);
        header.addView(label, new LinearLayout.LayoutParams(0, ui.dp(54), 1));
        avatars = ui.row();
        ui.clickable(avatars, ui.card, 14, this::members);
        header.addView(avatars, new LinearLayout.LayoutParams(-2, ui.dp(48)));
        header.addView(ui.tool("invite", "邀请", this::members), size(48, 52));
        roster(false, Collections.emptyList());

        LinearLayout history = ui.row();
        ui.surface(history, ui.card, 14, 3);
        undo = ui.tool("undo", "撤销", () -> host.history(false));
        redo = ui.tool("redo", "重做", () -> host.history(true));
        history.addView(undo, size(48, 48));
        history.addView(redo, size(48, 48));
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
        footer.addView(properties, propertyLayout);
        tools = ui.row();
        ui.surface(tools, ui.card, 20, 4);
        tools.setPadding(ui.dp(2), ui.dp(4), ui.dp(2), ui.dp(4));
        footer.addView(tools, new LinearLayout.LayoutParams(-1, -2));
        controls("select", "选择", () -> choose(Tool.SELECT));
        controls("pen", "画笔", () -> choose(Tool.PEN));
        controls("eraser", "橡皮", () -> choose(Tool.ERASE));
        controls("note", "便签", () -> choose(Tool.NOTE));
        controls("shape", "图形", () -> choose(Tool.SHAPE));
        controls("text", "文字", () -> choose(Tool.TEXT));
        controls("more", "更多", host::more);
        updateTool();
        renderStatus();
    }

    boolean night() { return ui.dark; }
    int background() { return ui.base; }
    void title(String name) { title.setText(name); }
    void zoom(int percent) { zoom.setText(percent + "% ▾"); }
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
        undo.setAlpha(hasUndo ? 1 : 0.38f);
        redo.setAlpha(hasRedo ? 1 : 0.38f);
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
        TextView me = avatar(UserProfile.icon(profile.avatar()), online ? RemoteCursorOverlay.color(self) : ui.muted);
        avatars.addView(me, size(27, 27));
        for (int i = 0; i < Math.min(peers.size(), 2); i++) {
            var peer = peers.get(i).state();
            LinearLayout.LayoutParams params = size(27, 27);
            params.setMarginStart(ui.dp(-4));
            avatars.addView(avatar(UserProfile.icon(peer.avatar), RemoteCursorOverlay.color(peer.id)), params);
        }
        if (peers.size() > 2) {
            TextView extra = ui.label("+" + (peers.size() - 2), 10, ui.accent, true);
            extra.setGravity(Gravity.CENTER);
            avatars.addView(extra, size(19, 27));
        }
        avatars.setContentDescription(online ? "协作成员，在线 " + (peers.size() + 1) + " 人" : "协作成员");
        if (memberSheet != null && memberSheet.showing()) memberSheet.update(online, peers);
    }

    private TextView avatar(String emoji, int color) {
        TextView view = ui.label(emoji, 14, Color.WHITE, true);
        view.setGravity(Gravity.CENTER);
        GradientDrawable circle = ui.rounded(color, 16);
        circle.setStroke(ui.dp(1), ui.card);
        view.setBackground(circle);
        return view;
    }

    private int waiting() { return objectPending + (ink == null ? 0 : ink.pendingCount()); }

    private void renderStatus() {
        ConnectionState state = ink == null ? ConnectionState.CONNECTING : ink.connectionState();
        boolean error = state == ConnectionState.ERROR || objectLink == SharedRoomObjects.Link.ERROR
                || ink != null && ink.failedDraftCount() > 0;
        boolean offline = state == ConnectionState.OFFLINE || objectLink == SharedRoomObjects.Link.OFFLINE;
        boolean unsupported = objectLink == SharedRoomObjects.Link.UNSUPPORTED;
        int pending = waiting();
        String label;
        int color;
        if (error) { label = "同步异常"; color = ui.dark ? 0xffffa4b0 : 0xffa32d49; }
        else if (offline) {
            label = ink != null && ink.initialized() ? "离线编辑" : "离线";
            color = ui.dark ? 0xffffcd80 : 0xff915014;
        } else if (state == ConnectionState.READY && unsupported) {
            label = objectPending > 0 ? "对象待同步" : pending == 0 ? "笔迹已同步" : "同步笔迹";
            color = ui.dark ? 0xffffcd80 : 0xff915014;
        } else if (state == ConnectionState.READY && objectLink == SharedRoomObjects.Link.READY && pending == 0) {
            label = "已同步";
            color = ui.dark ? 0xff8de6b9 : 0xff176b46;
        } else { label = state == ConnectionState.CONNECTING ? "正在连接" : "正在同步"; color = ui.accent; }
        status.setText(pending > 0 ? label + " · " + pending + " 项待同步" : label);
        status.setTextColor(color);
    }

    private void statusDetails() {
        StringBuilder details = new StringBuilder(status.getText());
        if (waiting() > 0) details.append("\n已保存到设备，连接恢复后继续上传。");
        if (objectLink == SharedRoomObjects.Link.UNSUPPORTED) details.append("\n当前服务端尚未提供对象同步。");
        if (ink != null && ink.failedDraftCount() > 0) details.append("\n有 ").append(ink.failedDraftCount()).append(" 项笔迹需要处理。");
        if (ink != null && ink.lastErrorMessage() != null && !ink.lastErrorMessage().isEmpty()) {
            details.append("\n").append(ink.lastErrorMessage());
        }
        new AlertDialog.Builder(activity).setTitle("同步详情").setMessage(details)
                .setPositiveButton("重新连接", (dialog, which) -> host.retry())
                .setNegativeButton("关闭", null).show();
    }

    private void members() {
        if (memberSheet != null && memberSheet.showing()) return;
        memberSheet = new RoomMemberSheet(activity, ui, profile, self, code, host::copyCode, host::share);
        memberSheet.update(online, peers);
        memberSheet.show();
    }

    private void zoomMenu() {
        new AlertDialog.Builder(activity).setTitle("画布视角")
                .setItems(new String[]{"放大", "缩小", "恢复 100%"}, (d, index) -> host.zoom(index)).show();
    }

    private void controls(String icon, String label, Runnable action) {
        tools.addView(ui.tool(icon, label, action), new LinearLayout.LayoutParams(0, ui.dp(53), 1));
    }

    private void updateTool() {
        int active = switch (tool) {
            case SELECT -> 0; case PEN -> 1; case ERASE -> 2; case NOTE -> 3;
            case SHAPE -> 4; case TEXT -> 5; case PAN -> 6;
        };
        for (int i = 0; i < tools.getChildCount(); i++) {
            View view = tools.getChildAt(i);
            view.setSelected(i == active);
            view.setBackgroundTintList(ColorStateList.valueOf(i == active ? ui.tint : ui.card));
        }
        updateProperties();
    }

    private void updateProperties() {
        properties.removeAllViews();
        properties.setVisibility(View.VISIBLE);
        switch (tool) {
            case SELECT:
                if (selected == null) properties.setVisibility(View.GONE);
                else {
                    if (ObjectScene.hasText(selected.getType())
                            && !ObjectScene.value(selected, cn.edu.btbu.whiteboard.core.ObjectProperty.LOCKED, false)) {
                        action("编辑文字", host::editText);
                    }
                    action("对象操作", host::objectMenu);
                }
                break;
            case PEN:
                swatches(PEN_COLORS, penColor, value -> { penColor = value; host.color(value); updateProperties(); });
                action("线宽 " + penWidth, () -> amounts("线宽", new int[]{2, 4, 6, 10, 16, 22}, host::width));
                break;
            case ERASE:
                action(pixel ? "像素擦除" : "整笔擦除", host::eraserKind);
                action("直径 " + eraserDiameter, () -> amounts("橡皮直径", new int[]{16, 28, 36, 60, 90}, host::eraserDiameter));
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
                action("字号", () -> amounts("字号", new int[]{16, 20, 24, 32, 44, 56}, host::width));
                break;
            default: properties.setVisibility(View.GONE);
        }
    }

    private void shapes() {
        ObjectType[] types = {ObjectType.RECTANGLE, ObjectType.ELLIPSE, ObjectType.TRIANGLE, ObjectType.DIAMOND,
                ObjectType.LINE, ObjectType.ARROW, ObjectType.ELBOW};
        List<String> labels = new ArrayList<>();
        for (ObjectType type : types) labels.add(shapeName(type));
        new AlertDialog.Builder(activity).setTitle("图形")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    shape = types[which];
                    choose(Tool.SHAPE);
                }).show();
    }

    private static String shapeName(ObjectType type) {
        return switch (type) {
            case RECTANGLE -> "矩形"; case ELLIPSE -> "圆形"; case TRIANGLE -> "三角形";
            case DIAMOND -> "菱形"; case LINE -> "直线"; case ARROW -> "箭头"; case ELBOW -> "折线";
            default -> "图形";
        };
    }

    private void action(String text, Runnable callback) {
        TextView button = ui.action(text, callback);
        button.setTextSize(12);
        button.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        properties.addView(button, new LinearLayout.LayoutParams(-2, ui.dp(48)));
    }

    private void swatches(int[] colors, int selected, IntConsumer change) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER);
        for (int i = 0; i < colors.length; i++) {
            int color = colors[i];
            FrameLayout target = new FrameLayout(activity);
            target.setContentDescription("颜色 " + (i + 1));
            target.setSelected(color == selected);
            ui.clickable(target, ui.card, 8, () -> change.accept(color));
            View swatch = new View(activity);
            GradientDrawable background = ui.rounded(color, 16);
            if (color == selected) background.setStroke(ui.dp(2), ui.accent);
            swatch.setBackground(background);
            target.addView(swatch, new FrameLayout.LayoutParams(ui.dp(23), ui.dp(23), Gravity.CENTER));
            row.addView(target, new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        }
        properties.addView(row, new LinearLayout.LayoutParams(0, -2, 1));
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
