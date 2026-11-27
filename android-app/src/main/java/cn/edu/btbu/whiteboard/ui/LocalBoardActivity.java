package cn.edu.btbu.whiteboard.ui;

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
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;

public final class LocalBoardActivity extends ComponentActivity {
    private static final int[] PEN_COLORS = {R.color.ink, R.color.pen_blue, R.color.pen_red};
    private static final float[] PEN_WIDTHS = {3f, 6f, 12f};
    private ActivityLocalBoardBinding binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String roomCode = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_CODE);
        String roomId = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_ID);
        PreviewRooms rooms = WhiteboardApp.from(this).previewRooms();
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
        binding.backToRooms.setOnClickListener(view -> finish());
        configurePenStyle();

        LocalBoardModel board = new ViewModelProvider(this).get(LocalBoardModel.class);
        board.bind(rooms.repository(), roomId);
        OnBackPressedCallback saveInProgress = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                Toast.makeText(LocalBoardActivity.this, R.string.wait_for_stroke,
                        Toast.LENGTH_SHORT).show();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, saveInProgress);
        board.observeSubmitting().observe(this, busy -> {
            saveInProgress.setEnabled(busy);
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
            binding.strokeCount.setText(snapshot.initialized()
                    ? getString(R.string.session_strokes, snapshot.strokeCount())
                    : getString(R.string.local_board_loading));
            updateBoardControls(board);
        });
        board.observeSubmission().observe(this, result -> {
            boolean saved = result.isSavedLocally();
            binding.submitStatus.setTextColor(getColor(saved ? R.color.secondary_text : R.color.pen_red));
            binding.submitStatus.setText(saved ? getString(R.string.saved_locally) : result.message());
            binding.submitStatus.setVisibility(View.VISIBLE);
        });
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
