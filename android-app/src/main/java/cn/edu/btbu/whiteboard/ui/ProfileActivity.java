package cn.edu.btbu.whiteboard.ui;

import android.os.Bundle;
import android.text.InputFilter;
import android.widget.ArrayAdapter;
import androidx.activity.ComponentActivity;
import cn.edu.btbu.whiteboard.databinding.ActivityProfileBinding;

public final class ProfileActivity extends ComponentActivity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ActivityProfileBinding ui = ActivityProfileBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());
        UserProfile profile = UserProfile.read(this);
        ui.nickname.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        ui.nickname.setText(profile.nickname());
        ui.avatar.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                UserProfile.avatars()));
        ui.avatar.setSelection(profile.avatar());
        ui.save.setOnClickListener(v -> {
            String name = ui.nickname.getText().toString().trim();
            if (name.isEmpty() || name.chars().anyMatch(Character::isISOControl)) {
                ui.nickname.setError("请输入有效昵称");
                return;
            }
            new UserProfile(name, ui.avatar.getSelectedItemPosition()).save(this);
            setResult(RESULT_OK);
            finish();
        });
    }
}
