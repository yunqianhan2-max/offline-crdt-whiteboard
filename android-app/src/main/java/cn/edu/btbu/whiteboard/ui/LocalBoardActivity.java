package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.SystemBarStyle;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;
import cn.edu.btbu.whiteboard.sync.OkHttpSyncTransport;
import cn.edu.btbu.whiteboard.sync.SyncClient;
import okhttp3.HttpUrl;

public final class LocalBoardActivity extends ComponentActivity {
    private static final int[] PEN_COLORS = {R.color.ink, R.color.pen_blue, R.color.pen_red};
    private static final float[] PEN_WIDTHS = {3f, 6f, 12f};
    private ActivityLocalBoardBinding binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String roomCode = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_CODE);
        String roomId = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_ID);
        boolean online = getIntent().getBooleanExtra(RoomActivity.EXTRA_ONLINE_ROOM, false);
        WhiteboardApp app = WhiteboardApp.from(this);
        if (roomCode == null || roomId == null) {
            finish();
            return;
        }

        EdgeToEdge.enable(this,
                SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                SystemBarStyle.light(Color.TRANSPARENT, getColor(R.color.ink)));
        binding = ActivityLocalBoardBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(binding.getRoot());

        binding.boardTitle.setText(getString(R.string.local_board_title, roomCode));
        binding.backToRooms.setOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        configurePenStyle();

        LocalBoardModel board = new ViewModelProvider(this).get(LocalBoardModel.class);
        if (online) {
            board.bind(app.boardRepository(), roomId, () -> createSyncClient(app),
                    app::attachNetworkMonitoring);
            binding.connectionStatus.setVisibility(View.VISIBLE);
            board.observeRoomState().observe(this, this::renderConnection);
        } else {
            board.bind(app.previewRooms().repository(), roomId, null, null);
        }
        binding.copyRoomCode.setOnClickListener(view -> copyToClipboard(
                "room-code", roomCode, R.string.room_code_copied));
        binding.copySummary.setOnClickListener(view -> copySummary(board, roomCode, roomId));
        OnBackPressedCallback leaveGuard = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (Boolean.TRUE.equals(board.observeSubmitting().getValue())) {
                    Toast.makeText(LocalBoardActivity.this, R.string.wait_for_stroke,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                new AlertDialog.Builder(LocalBoardActivity.this)
                        .setMessage(R.string.leave_unsaved_strokes)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.leave_discard_strokes, (dialog, which) -> finish())
                        .show();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, leaveGuard);
        board.observeSubmitting().observe(this, busy -> {
            leaveGuard.setEnabled(busy || !board.failedStrokeDrafts().isEmpty());
            binding.backToRooms.setEnabled(!busy);
            updateBoardControls(board);
        });
        binding.inkView.setOnStrokeFinished(board::addStroke);
        binding.inkView.setOnEraseFinished(board::eraseStrokes);
        binding.eraser.setOnCheckedChangeListener((view, enabled) -> {
            binding.inkView.setEraserEnabled(enabled);
            updateBoardControls(board);
        });
        binding.undoStroke.setOnClickListener(view -> board.undoLastStroke());
        board.observeBoard().observe(this, snapshot -> {
            binding.inkView.setStrokes(snapshot.visibleStrokes());
            if (snapshot.initialized()) {
                binding.strokeCount.setText(getString(
                        online ? R.string.online_strokes : R.string.session_strokes, snapshot.strokeCount()));
            } else {
                binding.strokeCount.setText(online ? R.string.waiting_snapshot : R.string.local_board_loading);
            }
            updateBoardControls(board);
        });
        binding.retryFailedStrokes.setOnClickListener(view -> board.retryFailedStrokes());
        binding.discardFailedStrokes.setOnClickListener(view -> board.discardFailedStrokes());
        board.observeFailedStrokes().observe(this, drafts -> {
            leaveGuard.setEnabled(Boolean.TRUE.equals(board.observeSubmitting().getValue()) || !drafts.isEmpty());
            binding.inkView.setFailedStrokes(drafts);
            binding.failedStrokeActions.setVisibility(drafts.isEmpty() ? View.GONE : View.VISIBLE);
            renderSubmission(board);
        });
        board.observeSubmission().observe(this, result -> renderSubmission(board));
    }

    private void renderSubmission(LocalBoardModel board) {
        int draftCount = board.failedStrokeDrafts().size();
        var result = board.observeSubmission().getValue();
        if (draftCount == 0 && result == null) {
            binding.submitStatus.setVisibility(View.GONE);
            return;
        }
        boolean saved = result != null && result.isSavedLocally();
        String status;
        if (draftCount > 0) {
            status = result != null && !saved && result.message() != null
                    ? getString(R.string.failed_strokes_reason, draftCount, result.message())
                    : getString(R.string.failed_strokes_count, draftCount);
        } else {
            status = saved ? getString(R.string.saved_locally) : result.message();
        }
        binding.submitStatus.setTextColor(getColor(
                saved && draftCount == 0 ? R.color.secondary_text : R.color.pen_red));
        binding.submitStatus.setText(status);
        binding.submitStatus.setVisibility(View.VISIBLE);
    }

    private void copySummary(LocalBoardModel board, String roomCode, String roomId) {
        var snapshot = board.observeBoard().getValue();
        RoomUiState room = board.observeRoomState() == null
                ? null : board.observeRoomState().getValue();
        String connection = room == null ? getString(R.string.room_offline)
                : getString(connectionLabel(room.connectionState()));
        int pending = room == null ? 0 : room.pendingCount();
        int failed = room == null ? board.failedStrokeDrafts().size() : room.failedDraftCount();
        String summary = "roomId=" + roomId
                + "\nroomCode=" + roomCode
                + "\nconnection=" + connection
                + "\ninitialized=" + (snapshot != null && snapshot.initialized())
                + "\nstrokes=" + (snapshot == null ? 0 : snapshot.strokeCount())
                + "\npending=" + pending
                + "\nfailedDrafts=" + failed;
        copyToClipboard("whiteboard-summary", summary, R.string.summary_copied);
    }

    private int connectionLabel(cn.edu.btbu.whiteboard.data.model.ConnectionState state) {
        switch (state) {
            case OFFLINE:
                return R.string.room_offline;
            case CONNECTING:
                return R.string.room_connecting;
            case SYNCING:
                return R.string.waiting_snapshot;
            case READY:
                return R.string.room_connected;
            case ERROR:
                return R.string.room_connection_failed;
            default:
                return R.string.room_offline;
        }
    }

    private void copyToClipboard(String label, String text, int message) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private static SyncClient createSyncClient(WhiteboardApp app) {
        HttpUrl endpoint = HttpUrl.get(app.serverBaseUrl()).newBuilder()
                .addPathSegments("ws/board").build();
        return new SyncClient(app.boardRepository(), new OkHttpSyncTransport(), endpoint.toString());
    }

    private void renderConnection(RoomUiState state) {
        int label = switch (state.connectionState()) {
            case OFFLINE -> R.string.room_offline;
            case CONNECTING -> R.string.room_connecting;
            case SYNCING -> R.string.waiting_snapshot;
            case READY -> R.string.room_connected;
            case ERROR -> R.string.room_connection_failed;
        };
        binding.connectionStatus.setText(getString(
                R.string.room_connection_with_pending, getString(label), state.pendingCount()));
    }

    private void updateBoardControls(LocalBoardModel board) {
        var snapshot = board.observeBoard().getValue();
        boolean busy = Boolean.TRUE.equals(board.observeSubmitting().getValue());
        boolean initialized = snapshot != null && snapshot.initialized();
        boolean eraserEnabled = binding.eraser.isChecked();
        binding.eraser.setEnabled(initialized && !board.isEraseInProgress());
        binding.penColor.setEnabled(!eraserEnabled);
        binding.penWidth.setEnabled(!eraserEnabled);
        binding.inkView.setEnabled(initialized && !board.isEraseInProgress()
                && (!eraserEnabled || !busy));
        binding.undoStroke.setEnabled(!busy && initialized && snapshot.strokeCount() > 0);
        binding.retryFailedStrokes.setEnabled(!busy && initialized);
        binding.discardFailedStrokes.setEnabled(!busy);
    }

    private void configurePenStyle() {
        binding.penWidth.setSelection(1);
        AdapterView.OnItemSelectedListener selection = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                int colorIndex = binding.penColor.getSelectedItemPosition();
                int widthIndex = binding.penWidth.getSelectedItemPosition();
                if (colorIndex >= 0 && widthIndex >= 0) {
                    binding.inkView.setPenStyle(getColor(PEN_COLORS[colorIndex]), PEN_WIDTHS[widthIndex]);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        };
        binding.penColor.setOnItemSelectedListener(selection);
        binding.penWidth.setOnItemSelectedListener(selection);
    }
}
