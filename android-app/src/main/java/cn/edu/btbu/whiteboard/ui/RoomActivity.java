package cn.edu.btbu.whiteboard.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.activity.ComponentActivity;
import androidx.lifecycle.ViewModelProvider;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.databinding.ActivityRoomBinding;

public final class RoomActivity extends ComponentActivity {
    static final String EXTRA_ROOM_CODE = "cn.edu.btbu.whiteboard.ROOM_CODE";
    static final String EXTRA_ROOM_ID = "cn.edu.btbu.whiteboard.LOCAL_ROOM_ID";
    private ActivityRoomBinding binding;
    private RoomEntryModel entry;
    private boolean openingBoard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityRoomBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        LocalRoomStore rooms = WhiteboardApp.from(this).previewRooms().localRooms();
        entry = new ViewModelProvider(this).get(RoomEntryModel.class);
        binding.createRoom.setOnClickListener(view -> {
            binding.roomCode.setError(null);
            entry.open(rooms::create);
        });
        binding.openRoom.setOnClickListener(view -> {
            binding.roomCode.setError(null);
            String code = binding.roomCode.getText().toString();
            entry.open(() -> rooms.findOpenable(code));
        });
        entry.loading().observe(this, busy -> updateControls());
        entry.result().observe(this, result -> {
            if (result == null) {
                return;
            }
            entry.consumeResult();
            if (result.room == null) {
                binding.roomCode.setError(getString(result.errorMessage));
            } else {
                openBoard(result.room);
            }
        });
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        openingBoard = false;
        updateControls();
    }

    private void updateControls() {
        boolean enabled = !openingBoard && !Boolean.TRUE.equals(entry.loading().getValue());
        binding.createRoom.setEnabled(enabled);
        binding.openRoom.setEnabled(enabled);
        binding.roomCode.setEnabled(enabled);
    }

    private void openBoard(RoomEntity room) {
        openingBoard = true;
        binding.roomCode.setText(room.roomCode);
        updateControls();
        Intent intent = new Intent(this, LocalBoardActivity.class);
        intent.putExtra(EXTRA_ROOM_CODE, room.roomCode);
        intent.putExtra(EXTRA_ROOM_ID, room.roomId);
        startActivity(intent);
    }
}
