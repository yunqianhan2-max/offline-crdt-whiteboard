package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.content.SharedPreferences;

record UserProfile(String nickname, int avatar) {
    private static final String[] AVATARS = {"🐼", "🐱", "🐶", "🦊", "🐧", "🐰", "🐯", "🐨"};

    static String icon(int index) {
        return index >= 0 && index < AVATARS.length ? AVATARS[index] : "🙂";
    }

    static String[] avatars() { return AVATARS.clone(); }

    static UserProfile read(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE);
        return new UserProfile(prefs.getString("nickname", ""), prefs.getInt("avatar", 0));
    }

    void save(Context context) {
        context.getSharedPreferences("profile", Context.MODE_PRIVATE).edit()
                .putString("nickname", nickname).putInt("avatar", avatar).apply();
    }
}
