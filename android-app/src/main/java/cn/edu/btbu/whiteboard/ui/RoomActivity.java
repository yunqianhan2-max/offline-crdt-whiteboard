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
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.databinding.ActivityRoomBinding;

public final class RoomActivity extends ComponentActivity {
    static final String EXTRA_ROOM_CODE = "cn.edu.btbu.whiteboard.ROOM_CODE";
    static final String EXTRA_ROOM_ID = "cn.edu.btbu.whiteboard.LOCAL_ROOM_ID";
    static final String EXTRA_ONLINE_ROOM = "cn.edu.btbu.whiteboard.ONLINE_ROOM";
    private ActivityRoomBinding binding;
    private RoomEntryModel entry;
    private final List<RoomEntity> cachedRooms = new ArrayList<>();
    private final List<RoomEntity> localCanvases = new ArrayList<>();
    private boolean openingBoard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityRoomBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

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
        binding.cachedRooms.setOnClickListener(view -> showCachedRooms());
        binding.localLibrary.setOnClickListener(view -> showLocalCanvases(rooms));
        entry.observeCachedRooms(rooms.database()).observe(this, saved -> {
            localCanvases.clear();
            for (RoomEntity room : saved) {
                if (room.roomCode != null) {
                    localCanvases.add(room);
                }
            }
        });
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
        entry.loading().observe(this, busy -> updateControls());
        entry.result().observe(this, result -> {
            if (result == null) {
                return;
            }
            entry.consumeResult();
            if (result.room == null) {
                binding.roomCode.setError(result.apiError == null
                        ? getString(result.errorMessage) : result.apiError);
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
        binding.localLibrary.setEnabled(enabled);
    }

    private void showLocalCanvases(LocalRoomStore rooms) {
        List<RoomEntity> choices = new ArrayList<>(localCanvases);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(R.string.local_library);
        if (choices.isEmpty()) {
            dialog.setMessage(R.string.local_library_empty).setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        CharSequence[] titles = new CharSequence[choices.size()];
        for (int index = 0; index < choices.size(); index++) {
            RoomEntity room = choices.get(index);
            titles[index] = getString(R.string.board_named_header,
                    room.roomCode, BoardFiles.title(this, room.roomId, room.lastOpenedAt));
        }
        dialog.setItems(titles, (view, index) ->
                entry.open(() -> rooms.findOpenable(choices.get(index).roomCode))).show();
    }

    private void showCachedRooms() {
        List<RoomEntity> choices = new ArrayList<>(cachedRooms);
        CharSequence[] codes = new CharSequence[choices.size()];
        for (int index = 0; index < choices.size(); index++) {
            codes[index] = choices.get(index).roomCode;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.cached_rooms)
                .setItems(codes, (dialog, index) -> entry.openCached(choices.get(index)))
                .show();
    }

    private void openBoard(RoomEntity room, boolean online) {
        openingBoard = true;
        binding.roomCode.setText(room.roomCode);
        updateControls();
        Intent intent = new Intent(this, LocalBoardActivity.class);
        intent.putExtra(EXTRA_ROOM_CODE, room.roomCode);
        intent.putExtra(EXTRA_ROOM_ID, room.roomId);
        intent.putExtra(EXTRA_ONLINE_ROOM, online);
        startActivity(intent);
    }
}
