package cn.edu.btbu.whiteboard.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.activity.ComponentActivity;

import java.util.Locale;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.databinding.ActivityRoomBinding;

public final class RoomActivity extends ComponentActivity {
    static final String EXTRA_ROOM_CODE = "cn.edu.btbu.whiteboard.ROOM_CODE";
    private boolean openingBoard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ActivityRoomBinding binding = ActivityRoomBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        PreviewRooms rooms = (PreviewRooms) getApplication();
        binding.createRoom.setOnClickListener(view -> {
            if (openingBoard) {
                return;
            }
            String code = rooms.createRoom();
            binding.roomCode.setText(code);
            openBoard(code);
        });
        binding.openRoom.setOnClickListener(view -> {
            String code = binding.roomCode.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (rooms.findRoomId(code) == null) {
                binding.roomCode.setError(getString(R.string.local_room_not_found));
                return;
            }
            openBoard(code);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        openingBoard = false;
    }

    private void openBoard(String code) {
        if (openingBoard) {
            return;
        }
        openingBoard = true;
        Intent intent = new Intent(this, LocalBoardActivity.class);
        intent.putExtra(EXTRA_ROOM_CODE, code);
        startActivity(intent);
    }
}
