package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.text.InputFilter;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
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
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;
import cn.edu.btbu.whiteboard.sync.OkHttpSyncTransport;
import cn.edu.btbu.whiteboard.sync.SyncClient;
import okhttp3.HttpUrl;

public final class LocalBoardActivity extends ComponentActivity {
    private int penColor = Color.rgb(16, 28, 44);
    private float penWidth = 6f;
    private float eraserDiameter = 36f;
    private boolean pixel;
    private BoardFiles files;
    private LocalBoardModel board;
    private List<BoardFiles.Page> pages;
    private String selectedPageId;
    private BoardFiles.Page displayedBackground;
    private BoardFiles.Page loadingBackground;
    private boolean changingPages;
    private boolean exporting;
    private String visitId = java.util.UUID.randomUUID().toString();
    private volatile long lastArrival;
    private final ScheduledExecutorService visitWorker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> visitPolling;
    private final SharedPreferences.OnSharedPreferenceChangeListener pageObserver = (prefs, key) -> {
        if (files.pagesKey().equals(key) && !changingPages && !isFinishing() && !isDestroyed()) {
            updatePages(files.cachedPages(), selectedPageId);
        }
    };
    private boolean browsing;
    private final java.util.Map<LocalInkView, Runnable> previewCleanup = new java.util.HashMap<>();
    private boolean connectedRoom;
    private OnlineRoomEditor onlineEditor;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> polling;
    private java.io.File preparedExport;
    private String exportType = "png";
    private final ActivityResultLauncher<String[]> picker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::openFile);
    private final ActivityResultLauncher<Intent> destination = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) copyExport(result.getData().getData());
                else discardExport();
            });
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

        SystemBarStyle bars = online ? SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
                : SystemBarStyle.dark(Color.TRANSPARENT);
        EdgeToEdge.enable(this, bars, bars);
        binding = ActivityLocalBoardBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(binding.getRoot());

        files = new BoardFiles(app, roomId, online);
        connectedRoom = online;
        pages = files.cachedPages();
        selectedPageId = pages.get(0).id();
        if (savedInstanceState != null) {
            visitId = savedInstanceState.getString("visitId", visitId);
            lastArrival = savedInstanceState.getLong("lastArrival");
            String prepared = savedInstanceState.getString("prepared");
            if (prepared != null) preparedExport = new java.io.File(getCacheDir(), prepared);
            exportType = savedInstanceState.getString("format", "png");
            penColor = savedInstanceState.getInt("color", penColor);
            penWidth = savedInstanceState.getFloat("width", penWidth);
            eraserDiameter = savedInstanceState.getFloat("diameter", eraserDiameter);
            pixel = savedInstanceState.getBoolean("pixel");
            String savedPage = savedInstanceState.getString("page");
            if (indexOfPage(savedPage) >= 0) selectedPageId = savedPage;
        }
        binding.boardTitle.setText(files.title());
        binding.roomLabel.setText(getString(R.string.local_board_title, roomCode));
        binding.rename.setOnClickListener(v -> rename());
        binding.boardTitle.setOnClickListener(v -> rename());
        binding.roomActions.setVisibility(online ? View.VISIBLE : View.GONE);
        binding.roomActions.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, v);
            menu.getMenu().add("分享房间码").setOnMenuItemClickListener(item -> {
                RoomActivity.shareRoom(this, roomCode);
                return true;
            });
            menu.getMenu().add("添加共享空白页").setOnMenuItemClickListener(item -> binding.addBlankPage.performClick());
            menu.getMenu().add("修改房间名称").setOnMenuItemClickListener(item -> binding.rename.performClick());
            menu.getMenu().add("导入图片或 PDF").setOnMenuItemClickListener(item -> binding.addFile.performClick());
            menu.getMenu().add("导出文件").setOnMenuItemClickListener(item -> {
                if (binding.export.isEnabled()) binding.export.performClick();
                else toast("请等待画布就绪");
                return true;
            });
            menu.show();
        });
        binding.addFile.setOnClickListener(v -> {
            if (canChangePages()) picker.launch(new String[]{"image/*", "application/pdf"});
        });
        binding.backToRooms.setOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        configurePenStyle();
        browsing = savedInstanceState == null ? !pages.get(indexOfPage(selectedPageId)).revision().equals("0")
                : savedInstanceState.getBoolean("browsing");
        binding.tools.setOnClickListener(v -> binding.toolPanel.setVisibility(
                binding.toolPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        binding.browse.setOnClickListener(v -> setMode(true, false));
        binding.draw.setOnClickListener(v -> setMode(false, false));
        binding.viewport.initialize(binding.inkView, new BoardViewport.Listener() {
            public void showPreview(BoardFiles.Page page, LocalInkView view) {
                var repository = online ? app.boardRepository() : app.previewRooms().repository();
                var snapshots = repository.observeBoard(page.id());
                snapshots.observe(LocalBoardActivity.this, snapshot -> view.setStrokes(snapshot.visibleStrokes()));
                Future<?> load = worker.submit(() -> {
                    try {
                        Bitmap image = files.loadImage(page);
                        runOnUiThread(() -> {
                            if (previewCleanup.containsKey(view)) {
                                view.setBoardBackground(image);
                                view.setTag(page);
                            }
                        });
                    } catch (IOException ex) {
                        android.util.Log.w("BoardFiles", "Could not load page preview", ex);
                    }
                });
                previewCleanup.put(view, () -> {
                    snapshots.removeObservers(LocalBoardActivity.this);
                    load.cancel(false);
                });
            }
            public void hidePreview(LocalInkView view) {
                previewCleanup.remove(view).run();
            }
            public void select(int index) {
                if (canChangePages()) updatePages(pages, pages.get(index).id());
            }
        });
        setMode(browsing, false);

        board = new ViewModelProvider(this).get(LocalBoardModel.class);
        if (online) {
            board.bind(app.boardRepository(), selectedPageId, () -> createSyncClient(app),
                    app::attachNetworkMonitoring);
            onlineEditor = new OnlineRoomEditor(this, binding, board, roomId, roomCode,
                    selectedPageId, files.title(), browsing, penColor, (int) penWidth,
                    pixel, (int) eraserDiameter, savedInstanceState);
            binding.connectionStatus.setVisibility(View.VISIBLE);
            board.observeRoomState().observe(this, this::renderConnection);
        } else {
            board.bind(app.previewRooms().repository(), selectedPageId, null, null);
        }
        binding.viewport.jumpTo(indexOfPage(selectedPageId));
        binding.addBlankPage.setOnClickListener(v -> changePages(files::addBlankPage, false));
        updatePages(pages, selectedPageId);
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
            updateBoardControls(board);
        });
        binding.export.setOnClickListener(view -> {
            if (!Boolean.TRUE.equals(board.observeSubmitting().getValue())) {
                selectExport();
            }
        });
        binding.inkView.setOnStrokeFinished(board::addStroke);
        binding.inkView.setOnEraseFinished(trail -> board.eraseStrokes(trail, eraserDiameter / 2f));
        binding.eraser.setOnCheckedChangeListener((view, enabled) -> {
            setMode(browsing && !enabled, enabled);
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
        String error = result == null || result.isSavedLocally() ? null : result.message();
        if (draftCount == 0 && error == null) {
            binding.submitStatus.setVisibility(View.GONE);
            return;
        }
        String status = error;
        if (draftCount > 0) {
            status = error == null
                    ? getString(R.string.failed_strokes_count, draftCount)
                    : getString(R.string.failed_strokes_reason, draftCount, error);
        }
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
        if (onlineEditor != null) onlineEditor.connection(state);
    }

    private void updateBoardControls(LocalBoardModel board) {
        var snapshot = board.observeBoard().getValue();
        boolean busy = Boolean.TRUE.equals(board.observeSubmitting().getValue());
        boolean initialized = !changingPages && snapshot != null && snapshot.initialized();
        boolean readyToDraw = initialized && pages.get(indexOfPage(selectedPageId)).equals(displayedBackground);
        boolean eraserEnabled = binding.eraser.isChecked();
        binding.export.setEnabled(readyToDraw && !exporting && !busy);
        binding.eraser.setEnabled(initialized && !board.isEraseInProgress());
        binding.penColor.setEnabled(!eraserEnabled);
        binding.penWidth.setEnabled(!eraserEnabled);
        binding.inkView.setEnabled(readyToDraw && !board.isEraseInProgress()
                && (!eraserEnabled || !busy));
        binding.undoStroke.setEnabled(initialized && !busy && snapshot.lastOwnStrokeId() != null);
        binding.retryFailedStrokes.setEnabled(!busy && initialized);
        binding.discardFailedStrokes.setEnabled(!busy);
        if (onlineEditor != null) onlineEditor.refreshHistory();
    }

    void onlineTool(boolean browse, boolean erase) {
        setMode(browse, erase);
        if (board != null) updateBoardControls(board);
    }

    void onlinePenColor(int color) {
        penColor = color;
        applyTools();
    }

    void onlinePenWidth(int width) {
        penWidth = width;
        applyTools();
    }

    void onlineEraser(int diameter, boolean toggleKind) {
        if (toggleKind) pixel = !pixel;
        else eraserDiameter = diameter;
        applyTools();
    }

    void onlinePages() {
        if (!canChangePages()) return;
        CharSequence[] labels = new CharSequence[pages.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(R.string.board_page, i + 1);
        new AlertDialog.Builder(this).setTitle(R.string.board_pages)
                .setSingleChoiceItems(labels, indexOfPage(selectedPageId), (dialog, index) -> {
                    dialog.dismiss();
                    if (canChangePages() && index < pages.size()) {
                        updatePages(pages, pages.get(index).id());
                        binding.viewport.jumpTo(index);
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void setMode(boolean browse, boolean erase) {
        browsing = browse;
        binding.viewport.setBrowsing(browse);
        binding.inkView.setEraserEnabled(erase);
        binding.eraser.setChecked(erase);
        binding.tools.setText(browse ? "浏览 ▾" : erase ? "橡皮 ▾" : "画笔 ▾");
        binding.toolPanel.setVisibility(View.GONE);
    }

    private void configurePenStyle() {
        applyTools();
        binding.penColor.setOnClickListener(v -> {
            LinearLayout box = panel();
            TextView sample = new TextView(this);
            box.addView(sample);
            int[] rgb = { Color.red(penColor), Color.green(penColor), Color.blue(penColor) };
            Runnable preview = () -> {
                int color = Color.rgb(rgb[0], rgb[1], rgb[2]);
                sample.setText(String.format(Locale.ROOT, "  #%06X", color & 0xffffff));
                sample.setBackgroundColor(color);
                sample.setTextColor(Color.luminance(color) > 0.4 ? Color.BLACK : Color.WHITE);
            };
            preview.run();
            String[] labels = {"红", "绿", "蓝"};
            for (int i = 0; i < rgb.length; i++) {
                final int channel = i;
                slider(box, labels[i], 0, 255, rgb[i], value -> {
                    rgb[channel] = value;
                    preview.run();
                });
            }
            new AlertDialog.Builder(this).setTitle("选择笔色").setView(box)
                    .setPositiveButton("确定", (d,w) -> {
                        penColor = Color.rgb(rgb[0], rgb[1], rgb[2]);
                        applyTools();
                    }).setNegativeButton("取消", null).show();
        });
        binding.penWidth.setOnClickListener(v -> {
            LinearLayout box = panel();
            slider(box, "线宽", 1, 100, (int) penWidth, value -> { penWidth = value; applyTools(); });
            new AlertDialog.Builder(this).setTitle("笔迹粗细").setView(box).setPositiveButton("完成", null).show();
        });
        binding.eraserSettings.setOnClickListener(v -> {
            LinearLayout box = panel();
            RadioGroup modes = new RadioGroup(this);
            RadioButton whole = new RadioButton(this), area = new RadioButton(this);
            whole.setText("笔迹橡皮"); area.setText("像素橡皮");
            modes.addView(whole); modes.addView(area); box.addView(modes);
            modes.check(pixel ? area.getId() : whole.getId());
            modes.setOnCheckedChangeListener((group,id) -> { pixel = id == area.getId(); applyTools(); });
            slider(box, "橡皮直径", 1, 200, (int) eraserDiameter, value -> { eraserDiameter = value; applyTools(); });
            new AlertDialog.Builder(this).setTitle("橡皮设置").setView(box)
                    .setPositiveButton("使用橡皮", (d,w) -> binding.eraser.setChecked(true)).show();
        });
    }

    private void applyTools() {
        binding.inkView.setPenStyle(penColor, penWidth);
        binding.inkView.setEraserStyle(pixel, eraserDiameter);
        binding.penWidth.setText("线宽 " + (int) penWidth);
        if (onlineEditor != null) onlineEditor.paintSettings(penColor, (int) penWidth, pixel, (int) eraserDiameter);
    }

    private LinearLayout panel() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad/2, pad, 0);
        return box;
    }

    private void slider(LinearLayout box, String label, int min, int max, int initial,
                        java.util.function.IntConsumer changed) {
        TextView caption = new TextView(this);
        caption.setText(label + "  " + initial);
        box.addView(caption);
        SeekBar bar = new SeekBar(this);
        bar.setContentDescription(label);
        bar.setMax(max - min);
        bar.setProgress(initial - min);
        box.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int value, boolean user) {
                caption.setText(label + "  " + (min + value));
                changed.accept(min + value);
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("visitId", visitId);
        out.putLong("lastArrival", lastArrival);
        if (preparedExport != null) out.putString("prepared", preparedExport.getName());
        out.putBoolean("browsing", browsing);
        out.putString("page", selectedPageId);
        out.putString("format", exportType);
        out.putInt("color", penColor);
        out.putFloat("width", penWidth);
        out.putFloat("diameter", eraserDiameter);
        out.putBoolean("pixel", pixel);
        if (onlineEditor != null) onlineEditor.save(out);
    }

    @Override protected void onStart() {
        super.onStart();
        if (files == null) return;
        files.observePages(pageObserver);
        if (!changingPages) updatePages(files.cachedPages(), selectedPageId);
        if (onlineEditor != null) onlineEditor.start();
        if (connectedRoom) {
            UserProfile profile = UserProfile.read(this);
            if (!profile.nickname().isEmpty()) visitPolling = visitWorker.scheduleWithFixedDelay(
                    () -> pollVisits(profile), 0, 3, TimeUnit.SECONDS);
        }
        if (connectedRoom) polling = worker.scheduleWithFixedDelay(() -> {
            try {
                List<BoardFiles.Page> updated = files.refreshPages();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showTitle();
                    if (!changingPages) updatePages(updated, selectedPageId);
                });
            } catch (Exception ex) {
                android.util.Log.d("BoardFiles", "Canvas refresh deferred", ex);
            }
        }, 0, 3, TimeUnit.SECONDS);
    }

    private void pollVisits(UserProfile profile) {
        try {
            if (lastArrival == 0) lastArrival = files.registerVisit(visitId, profile);
            var arrivals = files.arrivals(lastArrival);
            if (arrivals.length() == 0) return;
            List<String> names = new java.util.ArrayList<>();
            for (int i = 0; i < arrivals.length(); i++) {
                var visit = arrivals.getJSONObject(i);
                names.add(UserProfile.icon(visit.getInt("avatar")) + " " + visit.getString("nickname"));
                lastArrival = visit.getLong("seq");
            }
            runOnUiThread(() -> {
                if (getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    Toast.makeText(this, android.text.TextUtils.join("、", names) + " 加入了房间",
                            Toast.LENGTH_LONG).show();
                }
            });
        } catch (Exception ex) {
            android.util.Log.d("RoomVisits", "Will retry room presence", ex);
        }
    }

    @Override protected void onStop() {
        if (onlineEditor != null) onlineEditor.stop();
        if (files != null) files.removePageObserver(pageObserver);
        if (polling != null) polling.cancel(false);
        if (visitPolling != null) visitPolling.cancel(false);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (onlineEditor != null) onlineEditor.close();
        for (Runnable cleanup : previewCleanup.values()) cleanup.run();
        previewCleanup.clear();
        worker.shutdown();
        visitWorker.shutdownNow();
        super.onDestroy();
    }

    private interface FileAction { void run() throws Exception; }
    private void work(FileAction action) {
        worker.execute(() -> {
            try { action.run(); }
            catch (Exception ex) { toast("操作失败：" + ex.getLocalizedMessage()); }
        });
    }

    private void toast(String text) {
        runOnUiThread(() -> Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show());
    }

    private void showTitle() {
        String title = files.title();
        binding.boardTitle.setText(title);
        if (onlineEditor != null) onlineEditor.title(title);
    }

    private void rename() {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        input.setText(files.title());
        input.selectAll();
        new AlertDialog.Builder(this).setTitle("画布名称").setView(input)
                .setPositiveButton("保存", (d,w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) { toast("请输入画布名称"); return; }
                    work(() -> {
                        files.rename(name);
                        runOnUiThread(this::showTitle);
                    });
                }).setNegativeButton("取消", null).show();
    }

    private void openFile(Uri uri) {
        if (uri != null) changePages(() -> files.importFile(uri), true);
    }

    private boolean canChangePages() {
        if (changingPages) return false;
        RoomUiState state = board.observeRoomState().getValue();
        if (Boolean.TRUE.equals(board.observeSubmitting().getValue()) || state != null
                && state.connectionState() == ConnectionState.READY && state.pendingCount() > 0) {
            toast(getString(R.string.wait_for_stroke));
            return false;
        }
        if (!board.failedStrokeDrafts().isEmpty()) {
            toast(getString(R.string.page_unsaved_strokes));
            return false;
        }
        return true;
    }

    private int indexOfPage(String id) {
        for (int i = 0; i < pages.size(); i++) {
            if (pages.get(i).id().equals(id)) return i;
        }
        return -1;
    }

    private void updatePages(List<BoardFiles.Page> updated, String pageId) {
        pages = updated;
        int index = Math.max(indexOfPage(pageId), 0);
        BoardFiles.Page page = pages.get(index);
        LocalInkView preview = binding.viewport.previewOf(page);
        if (!page.id().equals(selectedPageId)) {
            selectedPageId = page.id();
            displayedBackground = null;
            loadingBackground = null;
            binding.inkView.cancelGesture();
            binding.inkView.setBoardBackground(null);
            if (preview != null && page.equals(preview.getTag())) {
                displayedBackground = page;
                binding.inkView.setBoardBackground(preview.boardBackground());
            }
            board.selectPage(selectedPageId);
            if (onlineEditor != null) onlineEditor.selectPage(selectedPageId);
            updateBoardControls(board);
        }
        String pageNumber = changingPages ? getString(R.string.adding_board_pages)
                : getString(R.string.board_page_position, index + 1, pages.size());
        if (!pageNumber.contentEquals(binding.pageNumber.getText())) binding.pageNumber.setText(pageNumber);
        binding.viewport.setPages(pages, index);
        binding.addBlankPage.setEnabled(!changingPages);
        binding.addFile.setEnabled(!changingPages);
        if (!page.equals(displayedBackground) && !page.equals(loadingBackground)) loadPageBackground(page);
    }

    private void loadPageBackground(BoardFiles.Page page) {
        loadingBackground = page;
        worker.execute(() -> {
            Bitmap image = null;
            boolean loaded = false;
            try {
                image = files.loadImage(page);
                loaded = true;
            } catch (IOException ex) {
                android.util.Log.d("BoardFiles", "Page background refresh deferred", ex);
            } finally {
                Bitmap result = image;
                boolean success = loaded;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || loadingBackground != page) {
                        if (result != null) result.recycle();
                        return;
                    }
                    loadingBackground = null;
                    if (success) {
                        displayedBackground = page;
                        binding.inkView.setBoardBackground(result);
                        updateBoardControls(board);
                    }
                });
            }
        });
    }

    private void changePages(Callable<BoardFiles.Addition> action, boolean browseResult) {
        if (!canChangePages()) return;
        changingPages = true;
        binding.inkView.cancelGesture();
        updatePages(pages, selectedPageId);
        updateBoardControls(board);
        worker.execute(() -> {
            BoardFiles.Addition addition = null;
            try {
                addition = action.call();
            } catch (Exception ex) {
                toast("操作失败：" + ex.getLocalizedMessage());
            } finally {
                BoardFiles.Addition result = addition;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    changingPages = false;
                    updatePages(result == null ? files.cachedPages() : result.pages(),
                            result == null ? selectedPageId : result.firstPageId());
                    if (result != null) {
                        binding.viewport.jumpTo(indexOfPage(selectedPageId));
                        setMode(browseResult, false);
                    }
                    updateBoardControls(board);
                });
            }
        });
    }

    private void selectExport() {
        String[] formats = {"pdf", "png", "jpg", "pdf"};
        String[] options = connectedRoom ? new String[]{"当前页 PDF", "当前页 PNG", "当前页 JPG", "房间全部已同步页面 PDF"}
                : new String[]{"当前页 PDF", "当前页 PNG", "当前页 JPG"};
        String[] mime = {"application/pdf", "image/png", "image/jpeg", "application/pdf"};
        new AlertDialog.Builder(this).setTitle("导出画布").setItems(options, (d,i) -> {
            boolean wholeRoom = i == 3;
            exportType = formats[i];
            String name = files.title();
            if (!wholeRoom && pages.size() > 1) name += "-" + (indexOfPage(selectedPageId) + 1);
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime[i]).putExtra(Intent.EXTRA_TITLE, name + "." + exportType);
            Bitmap bitmap = wholeRoom ? null : binding.inkView.exportBoard();
            String format = exportType;
            exporting = true;
            updateBoardControls(board);
            if (wholeRoom) toast("正在准备全部已同步页面");
            work(() -> {
                try {
                    java.io.File target = java.io.File.createTempFile("board-", "." + format, getCacheDir());
                    try (OutputStream out = new java.io.FileOutputStream(target)) {
                        if (wholeRoom) files.exportSharedPdf(out);
                        else writeExport(bitmap, format, out);
                    } catch (Exception ex) {
                        target.delete();
                        throw ex;
                    }
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) { target.delete(); return; }
                        preparedExport = target;
                        destination.launch(intent);
                    });
                } finally {
                    if (bitmap != null) bitmap.recycle();
                    runOnUiThread(() -> {
                        exporting = false;
                        if (!isDestroyed() && !isFinishing()) updateBoardControls(board);
                    });
                }
            });
        }).show();
    }

    static void writeExport(Bitmap board, String format, OutputStream out) throws IOException {
        if ("pdf".equals(format)) {
            PdfDocument doc = new PdfDocument();
            try {
                PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(1000,1000,1).create());
                page.getCanvas().drawBitmap(board, null, new android.graphics.Rect(0,0,1000,1000), null);
                doc.finishPage(page);
                doc.writeTo(out);
            } finally { doc.close(); }
        } else if (!board.compress("png".equals(format) ? Bitmap.CompressFormat.PNG
                : Bitmap.CompressFormat.JPEG, 95, out)) throw new IOException("图片编码失败");
    }

    private void discardExport() {
        if (preparedExport != null) preparedExport.delete();
        preparedExport = null;
    }

    private void copyExport(Uri uri) {
        java.io.File source = preparedExport;
        preparedExport = null;
        work(() -> {
            if (source == null) throw new IOException("请重新导出画布");
            try (java.io.FileInputStream input = new java.io.FileInputStream(source);
                 OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("无法打开目标文件");
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
            } finally {
                source.delete();
            }
            toast("画布已导出");
        });
    }
}
