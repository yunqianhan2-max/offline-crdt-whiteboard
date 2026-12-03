package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.ComponentActivity;
import androidx.lifecycle.ViewModelProvider;

import java.util.ArrayList;
import java.util.List;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.databinding.ActivityRoomBinding;

public final class RoomActivity extends ComponentActivity {
    static final String EXTRA_ROOM_CODE = "cn.edu.btbu.whiteboard.ROOM_CODE";
    static final String EXTRA_ROOM_ID = "cn.edu.btbu.whiteboard.LOCAL_ROOM_ID";
    static final String EXTRA_ONLINE_ROOM = "cn.edu.btbu.whiteboard.ONLINE_ROOM";
    private ActivityRoomBinding binding;
    private RoomEntryModel entry;
    private final List<RoomEntity> cachedRooms = new ArrayList<>();
    private final List<RoomEntity> localRooms = new ArrayList<>();
    private boolean openingBoard;
    private final androidx.activity.result.ActivityResultLauncher<Intent> editProfile =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                if (UserProfile.read(this).nickname().isEmpty()) finish();
                else showProfile();
            });

    private void showProfile() {
        UserProfile profile = UserProfile.read(this);
        binding.profile.setText(UserProfile.icon(profile.avatar()) + "  " + profile.nickname());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityRoomBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        showProfile();
        binding.profile.setOnClickListener(v -> editProfile.launch(new Intent(this, ProfileActivity.class)));
        if (savedInstanceState == null && UserProfile.read(this).nickname().isEmpty()) {
            editProfile.launch(new Intent(this, ProfileActivity.class));
        }

        WhiteboardApp app = WhiteboardApp.from(this);
        LocalRoomStore rooms = app.previewRooms().localRooms();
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
        binding.createOnlineRoom.setOnClickListener(view -> {
            binding.roomCode.setError(null);
            entry.openOnline(app.database(), app.roomApi()::createRoom);
        });
        binding.joinOnlineRoom.setOnClickListener(view -> {
            binding.roomCode.setError(null);
            String code = binding.roomCode.getText().toString();
            entry.openOnline(app.database(), callback -> app.roomApi().findByCode(code, callback));
        });
        rooms.observeRooms().observe(this, saved -> {
            localRooms.clear();
            for (RoomEntity room : saved) {
                if (room.roomCode != null) localRooms.add(room);
            }
            updateControls();
        });
        binding.localLibrary.setOnClickListener(view -> showRooms(localRooms, false));
        binding.cachedRooms.setOnClickListener(view -> showRooms(cachedRooms, true));
        entry.observeCachedRooms(app.database()).observe(this, roomsOnDevice -> {
            cachedRooms.clear();
            for (RoomEntity cached : roomsOnDevice) {
                if (cached.roomCode != null) {
                    cachedRooms.add(cached);
                }
            }
            binding.cachedRooms.setVisibility(cachedRooms.isEmpty() ? View.GONE : View.VISIBLE);
            updateControls();
        });
        binding.resetServer.setOnClickListener(view -> {
            app.resetServerBaseUrl();
            binding.roomError.setVisibility(View.GONE);
            binding.resetServer.setVisibility(View.GONE);
        });
        entry.loading().observe(this, busy -> {
            if (Boolean.TRUE.equals(busy)) {
                binding.roomError.setVisibility(View.GONE);
                binding.resetServer.setVisibility(View.GONE);
            }
            updateControls();
        });
        entry.result().observe(this, result -> {
            if (result == null) {
                return;
            }
            entry.consumeResult();
            if (result.room == null) {
                String message = result.apiError == null ? getString(result.errorMessage)
                        : getString(R.string.room_endpoint_error, result.apiError, app.serverBaseUrl());
                binding.roomError.setText(message);
                binding.roomError.setVisibility(View.VISIBLE);
                if (result.online && !WhiteboardApp.DEFAULT_SERVER_BASE_URL.equals(app.serverBaseUrl())) {
                    binding.resetServer.setVisibility(View.VISIBLE);
                }
            } else {
                openBoard(result.room, result.online);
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
        binding.createOnlineRoom.setEnabled(enabled);
        binding.joinOnlineRoom.setEnabled(enabled);
        binding.cachedRooms.setEnabled(enabled);
        binding.localLibrary.setEnabled(enabled && !localRooms.isEmpty());
    }

    private void showRooms(List<RoomEntity> rooms, boolean online) {
        List<RoomEntity> choices = new ArrayList<>(rooms);
        CharSequence[] codes = new CharSequence[choices.size()];
        for (int index = 0; index < choices.size(); index++) {
            RoomEntity room = choices.get(index);
            codes[index] = BoardFiles.title(this, room.roomId, room.lastOpenedAt) + "  ·  " + room.roomCode;
        }
        new AlertDialog.Builder(this)
                .setTitle(online ? getString(R.string.cached_rooms) : "我的本机画布")
                .setItems(codes, (dialog, index) -> openBoard(choices.get(index), online))
                .show();
    }

    private void openBoard(RoomEntity room, boolean online) {
        openingBoard = true;
        binding.roomCode.setText(room.roomCode);
        updateControls();
        Intent intent = new Intent(this, LocalBoardActivity.class);
        BoardFiles.title(this, room.roomId, room.lastOpenedAt);
        intent.putExtra(EXTRA_ROOM_CODE, room.roomCode);
        intent.putExtra(EXTRA_ROOM_ID, room.roomId);
        intent.putExtra(EXTRA_ONLINE_ROOM, online);
        startActivity(intent);
    }
}
