package cn.edu.btbu.whiteboard.ui;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

import cn.edu.btbu.whiteboard.R;

final class RoomMemberSheet {
    private final Dialog dialog;
    private final LocalBoardActivity host;
    private final BoardChrome ui;
    private final LinearLayout roster;
    private final UserProfile profile;
    private final String self;

    RoomMemberSheet(LocalBoardActivity host, BoardChrome ui, UserProfile profile, String self, String code,
                    Runnable copy, Runnable share) {
        this.host = host;
        this.ui = ui;
        this.profile = profile;
        this.self = self;
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout surface = ui.column();
        surface.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(18));
        ui.surface(surface, ui.card, 24, 0);
        surface.addView(ui.label(host.getString(R.string.member_roster), 21, ui.text, true));
        TextView room = ui.label(host.getString(R.string.room_member_code, code), 14, ui.muted, false);
        room.setPadding(0, ui.dp(4), 0, ui.dp(8));
        surface.addView(room);
        ScrollView scroll = new ScrollView(host);
        roster = ui.column();
        scroll.addView(roster);
        surface.addView(scroll, new LinearLayout.LayoutParams(-1, ui.dp(200)));
        LinearLayout actions = ui.row();
        actions.addView(ui.action(host.getString(R.string.copy_invite), copy), new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams shareParams = new LinearLayout.LayoutParams(0, -2, 1);
        shareParams.setMarginStart(ui.dp(8));
        actions.addView(ui.action(host.getString(R.string.share_room), share), shareParams);
        surface.addView(actions);
        dialog.setContentView(surface);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setWindowAnimations(cn.edu.btbu.whiteboard.R.style.RoomSheetMotion);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.42f);
            window.setLayout(-1, -2);
        }
    }

    void show() { dialog.show(); }
    void close() { dialog.dismiss(); }
    boolean showing() { return dialog.isShowing(); }

    void update(boolean connected, List<RoomPresenceSession.Member> peers) {
        roster.removeAllViews();
        String name = profile.nickname().isEmpty() ? host.getString(R.string.guest) : profile.nickname();
        add(host.getString(R.string.room_member_self, name), profile.avatar(), self, connected);
        if (!connected) {
            TextView unavailable = ui.label(host.getString(R.string.member_unavailable), 13, ui.muted, false);
            unavailable.setPadding(0, ui.dp(12), 0, 0);
            roster.addView(unavailable);
        }
        for (RoomPresenceSession.Member member : peers) {
            var peer = member.state();
            add(peer.nickname, peer.avatar, peer.id, true);
        }
    }

    private void add(String name, int avatar, String id, boolean online) {
        LinearLayout row = ui.row();
        TextView icon = ui.label(UserProfile.icon(avatar), 19, Color.WHITE, true);
        icon.setGravity(Gravity.CENTER);
        ui.surface(icon, RemoteCursorOverlay.color(id), 24, 0);
        row.addView(icon, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        LinearLayout label = ui.column();
        label.setPadding(ui.dp(10), 0, 0, 0);
        TextView title = ui.label(name, 15, ui.text, true);
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.addView(title);
        label.addView(ui.label(host.getString(online ? R.string.member_online : R.string.member_local), 12, online ? ui.success : ui.muted, false));
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.setMinimumHeight(ui.dp(53));
        roster.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
}
