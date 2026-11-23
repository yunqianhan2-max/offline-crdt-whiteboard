package cn.edu.btbu.whiteboard.ui;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.ComponentActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;

import java.util.List;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;

public final class LocalBoardActivity extends ComponentActivity {
    private ActivityLocalBoardBinding binding;
    private LocalBoardModel board;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        binding = ActivityLocalBoardBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), binding.getRoot());
        bars.setAppearanceLightStatusBars(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            bars.setAppearanceLightNavigationBars(true);
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(binding.getRoot());

        board = new ViewModelProvider(this).get(LocalBoardModel.class);
        binding.inkView.setOnStrokeFinished((points, color, width) -> {
            board.addStroke(points, color, width);
            render();
        });
        binding.undoStroke.setOnClickListener(view -> {
            board.undoLastStroke();
            render();
        });
        render();
    }

    private void render() {
        List<InkStroke> visible = board.visibleStrokes();
        binding.inkView.setStrokes(visible);
        binding.strokeCount.setText(getString(R.string.session_strokes, visible.size()));
        binding.undoStroke.setEnabled(!visible.isEmpty());
    }
}
