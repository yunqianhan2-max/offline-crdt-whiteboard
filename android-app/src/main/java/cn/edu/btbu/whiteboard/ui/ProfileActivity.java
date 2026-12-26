package cn.edu.btbu.whiteboard.ui;

import android.graphics.Canvas;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.ComponentActivity;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.databinding.ActivityProfileBinding;

public final class ProfileActivity extends ComponentActivity {
    private static final int MAX_NAME_LENGTH = 24;
    private ActivityProfileBinding binding;
    private TextView memberName, memberAvatar;
    private View cursor;
    private String previewName;
    private boolean edited;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        binding = ActivityProfileBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        BoardChrome.insets(this, binding.getRoot(), binding.getRoot(), binding.getRoot());
        BoardChrome ui = new BoardChrome(this);
        ui.surface(binding.profilePreview, ui.card, 16, 0);
        binding.profilePreview.addView(ui.label(getString(R.string.profile_preview), 15, ui.text, true));
        LinearLayout roster = ui.row();
        roster.setPadding(0, ui.dp(8), 0, 0);
        int cursorColor = RemoteCursorOverlay.color("profile-preview");
        memberAvatar = ui.avatar("", cursorColor);
        memberName = ui.label("", 14, ui.text, true);
        memberName.setPadding(ui.dp(8), 0, 0, 0);
        roster.addView(memberAvatar, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        roster.addView(memberName, new LinearLayout.LayoutParams(0, -2, 1));
        binding.profilePreview.addView(roster);

        RemoteCursorOverlay overlay = new RemoteCursorOverlay();
        cursor = new View(this) {
            @Override protected void onDraw(Canvas canvas) {
                canvas.save();
                canvas.translate(ui.dp(8), ui.dp(5));
                float density = getResources().getDisplayMetrics().density;
                canvas.scale(density, density);
                overlay.drawCursor(canvas, previewName, cursorColor, 255);
                canvas.restore();
            }
        };
        binding.profilePreview.addView(cursor, new LinearLayout.LayoutParams(-1, ui.dp(42)));

        UserProfile profile = UserProfile.read(this);
        binding.nickname.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME_LENGTH)});
        binding.nickname.setText(profile.nickname());
        binding.avatar.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                UserProfile.avatars()));
        binding.avatar.setSelection(profile.avatar());
        binding.avatar.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { refresh(); }
            @Override public void onNothingSelected(AdapterView<?> parent) { refresh(); }
        });
        binding.nickname.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable value) {
                edited = true;
                refresh();
            }
        });
        binding.save.setOnClickListener(v -> {
            edited = true;
            if (!refresh()) {
                binding.nickname.requestFocus();
                return;
            }
            new UserProfile(binding.nickname.getText().toString(), binding.avatar.getSelectedItemPosition()).save(this);
            setResult(RESULT_OK);
            finish();
        });
        refresh();
    }

    private static boolean isSpace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }

    private boolean refresh() {
        String name = binding.nickname.getText().toString();
        String trimmed = name.trim();
        int error = name.codePoints().allMatch(ProfileActivity::isSpace) ? R.string.profile_name_required
                : isSpace(name.codePointAt(0)) || isSpace(name.codePointBefore(name.length()))
                ? R.string.profile_name_outer_spaces
                : name.chars().anyMatch(Character::isISOControl) ? R.string.profile_name_invalid : 0;
        binding.nicknameCount.setText(getString(R.string.profile_name_count, name.length(), MAX_NAME_LENGTH));
        binding.nicknameError.setVisibility(error != 0 && edited ? View.VISIBLE : View.GONE);
        if (error != 0 && edited) binding.nicknameError.setText(error);
        previewName = error == R.string.profile_name_required ? getString(R.string.profile_name_placeholder) : trimmed;
        memberName.setText(previewName);
        memberAvatar.setText(UserProfile.icon(binding.avatar.getSelectedItemPosition()));
        cursor.setContentDescription(getString(R.string.profile_cursor_description, previewName));
        cursor.invalidate();
        return error == 0;
    }
}
