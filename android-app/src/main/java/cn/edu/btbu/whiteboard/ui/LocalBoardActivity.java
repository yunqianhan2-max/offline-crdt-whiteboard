package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.SystemBarStyle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModelProvider;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.data.BoardRepository;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;
import cn.edu.btbu.whiteboard.sync.OkHttpSyncTransport;
import cn.edu.btbu.whiteboard.sync.SyncClient;
import okhttp3.HttpUrl;

public final class LocalBoardActivity extends ComponentActivity {
    private static final int[] PEN_COLORS = {R.color.ink, R.color.pen_blue, R.color.pen_red};
    private static final float[] PEN_WIDTHS = {3f, 6f, 12f};
    private ActivityLocalBoardBinding binding;
    private LocalBoardModel board;
    private BoardRepository repository;
    private BoardFiles files;
    private String roomCode;
    private boolean online;
    private boolean browsing;
    private boolean pixelEraser;
    private boolean fileBusy;
    private boolean connectionReady;
    private String exportFormat;
    private List<BoardFiles.Page> pages = Collections.emptyList();
    private BoardFiles.Page activePage;
    private LiveData<BoardSnapshot> observedBoard;
    private LiveData<RoomUiState> observedRoom;
    private SharedPreferences.OnSharedPreferenceChangeListener pageListener;
    private final Map<LocalInkView, LiveData<BoardSnapshot>> previews = new HashMap<>();
    private final ExecutorService fileWorker = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String[]> importPicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) changePages(() -> files.importFile(uri));
            });
    private final ActivityResultLauncher<Intent> exportPicker =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    exportTo(result.getData().getData());
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        roomCode = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_CODE);
        String roomId = getIntent().getStringExtra(RoomActivity.EXTRA_ROOM_ID);
        online = getIntent().getBooleanExtra(RoomActivity.EXTRA_ONLINE_ROOM, false);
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

        files = new BoardFiles(app, roomId, online);
        pages = files.cachedPages();
        String restoredPage = savedInstanceState == null ? roomId : savedInstanceState.getString("boardPage", roomId);
        activePage = pages.get(findPage(restoredPage));
        browsing = savedInstanceState == null ? pages.size() > 1 : savedInstanceState.getBoolean("boardBrowsing");
        pixelEraser = savedInstanceState != null && savedInstanceState.getBoolean("pixelEraser");
        exportFormat = savedInstanceState == null ? null : savedInstanceState.getString("exportFormat");
        board = new ViewModelProvider(this).get(LocalBoardModel.class);
        if (online) {
            repository = app.boardRepository();
            board.bind(repository, activePage.id(), () -> createSyncClient(app),
                    app::attachNetworkMonitoring);
            binding.connectionStatus.setVisibility(View.VISIBLE);
        } else {
            repository = app.previewRooms().repository();
            board.bind(repository, activePage.id(), null, null);
        }
        activePage = pages.get(findPage(board.pageId()));
        binding.copyRoomCode.setOnClickListener(view -> copyToClipboard(
                "room-code", roomCode, R.string.room_code_copied));
        binding.copySummary.setOnClickListener(view -> copySummary(board, roomCode, board.pageId()));
        binding.viewport.initialize(binding.inkView, new BoardViewport.Listener() {
            @Override
            public void showPreview(BoardFiles.Page page, LocalInkView view) {
                LiveData<BoardSnapshot> data = repository.observeBoard(page.id());
                previews.put(view, data);
                data.observe(LocalBoardActivity.this, snapshot -> view.setStrokes(snapshot.visibleStrokes()));
                loadBackground(page, view);
            }

            @Override
            public void hidePreview(LocalInkView view) {
                LiveData<BoardSnapshot> data = previews.remove(view);
                if (data != null) data.removeObservers(LocalBoardActivity.this);
            }

            @Override
            public void select(int index) {
                selectPage(index, false);
            }
        });
        binding.previousPage.setOnClickListener(view -> selectPage(findPage(activePage.id()) - 1, true));
        binding.nextPage.setOnClickListener(view -> selectPage(findPage(activePage.id()) + 1, true));
        binding.draw.setOnClickListener(view -> {
            browsing = !browsing;
            binding.inkView.cancelGesture();
            updateBoardControls(board);
        });
        binding.addBlankPage.setOnClickListener(view -> changePages(files::addBlankPage));
        binding.boardFileActions.setOnClickListener(this::showFileActions);
        binding.inkView.setEraserStyle(pixelEraser, LocalInkView.ERASER_RADIUS * 2);
        pageListener = (preferences, key) -> {
            if (files.pagesKey().equals(key)) updatePages(files.cachedPages(), activePage.id(), false);
        };
        files.observePages(pageListener);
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
        binding.inkView.setOnStrokeFinished((stroke, done) -> board.addStroke(stroke, done));
        binding.inkView.setOnEraseFinished(board::eraseStrokes);
        binding.eraser.setOnCheckedChangeListener((view, enabled) -> {
            binding.inkView.setEraserEnabled(enabled);
            updateBoardControls(board);
        });
        binding.undoStroke.setOnClickListener(view -> board.undoLastStroke());
        binding.retryFailedStrokes.setOnClickListener(view -> board.retryFailedStrokes());
        binding.discardFailedStrokes.setOnClickListener(view -> board.discardFailedStrokes());
        board.observeFailedStrokes().observe(this, drafts -> {
            leaveGuard.setEnabled(Boolean.TRUE.equals(board.observeSubmitting().getValue()) || !drafts.isEmpty());
            binding.inkView.setFailedStrokes(drafts);
            binding.failedStrokeActions.setVisibility(drafts.isEmpty() ? View.GONE : View.VISIBLE);
            renderSubmission(board);
        });
        board.observeSubmission().observe(this, result -> renderSubmission(board));
        observeActivePage();
        showPages(true);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (activePage == null) return;
        state.putString("boardPage", activePage.id());
        state.putBoolean("boardBrowsing", browsing);
        state.putBoolean("pixelEraser", pixelEraser);
        state.putString("exportFormat", exportFormat);
    }

    @Override
    protected void onDestroy() {
        if (pageListener != null) files.removePageObserver(pageListener);
        fileWorker.shutdown();
        super.onDestroy();
    }

    private void observeActivePage() {
        if (observedBoard != null) observedBoard.removeObservers(this);
        if (observedRoom != null) observedRoom.removeObservers(this);
        observedBoard = board.observeBoard();
        observedRoom = board.observeRoomState();
        binding.inkView.cancelGesture();
        binding.inkView.setStrokes(Collections.emptyList());
        binding.strokeCount.setText(online ? R.string.waiting_snapshot : R.string.local_board_loading);
        observedBoard.observe(this, snapshot -> {
            binding.inkView.setStrokes(snapshot.visibleStrokes());
            if (snapshot.initialized()) {
                binding.strokeCount.setText(getString(
                        online ? R.string.online_strokes : R.string.session_strokes, snapshot.strokeCount()));
            } else {
                binding.strokeCount.setText(online ? R.string.waiting_snapshot : R.string.local_board_loading);
            }
            updateBoardControls(board);
        });
        connectionReady = false;
        if (observedRoom != null) observedRoom.observe(this, this::renderConnection);
    }

    private int findPage(String id) {
        for (int index = 0; index < pages.size(); index++) {
            if (pages.get(index).id().equals(id)) return index;
        }
        return 0;
    }

    private void selectPage(int index, boolean jump) {
        if (index < 0 || index >= pages.size()) return;
        BoardFiles.Page target = pages.get(index);
        if (!target.id().equals(board.pageId())) {
            if (fileBusy || !board.openPage(target.id())) {
                Toast.makeText(this, R.string.board_finish_drafts, Toast.LENGTH_SHORT).show();
                return;
            }
            activePage = target;
            observeActivePage();
        }
        showPages(jump);
    }

    private void updatePages(List<BoardFiles.Page> updated, String selected, boolean jump) {
        if (updated.isEmpty()) return;
        pages = updated;
        int index = findPage(selected);
        if (!pages.get(index).id().equals(board.pageId())) {
            selectPage(index, jump);
        } else {
            activePage = pages.get(index);
            showPages(jump);
        }
    }

    private void showPages(boolean jump) {
        int index = findPage(activePage.id());
        binding.viewport.setPages(pages, index);
        if (jump) binding.viewport.jumpTo(index);
        binding.pageNumber.setText(getString(R.string.board_page_number, index + 1, pages.size()));
        String name = files.savedName();
        binding.boardTitle.setText(name == null
                ? getString(R.string.local_board_title, roomCode)
                : getString(R.string.board_named_header, roomCode, name));
        binding.inkView.setBoardBackground(null);
        loadBackground(activePage, binding.inkView);
        updateBoardControls(board);
    }

    private void loadBackground(BoardFiles.Page page, LocalInkView view) {
        fileWorker.execute(() -> {
            try {
                Bitmap background = files.loadImage(page);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    if (view == binding.inkView ? page.equals(activePage) : binding.viewport.previewOf(page) == view) {
                        view.setBoardBackground(background);
                    }
                });
            } catch (Exception error) {
                android.util.Log.w("LocalBoardActivity", "Cannot load page background", error);
            }
        });
    }

    private void showFileActions(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.board_import);
        menu.getMenu().add(0, 2, 0, R.string.board_export);
        menu.getMenu().add(0, 3, 0, R.string.board_rename);
        menu.getMenu().add(0, 4, 0, pixelEraser ? R.string.board_whole_erase : R.string.board_pixel_erase);
        if (online) menu.getMenu().add(0, 5, 0, R.string.board_refresh);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> importPicker.launch(new String[]{"image/*", "application/pdf"});
                case 2 -> chooseExport();
                case 3 -> renameBoard();
                case 4 -> {
                    pixelEraser = !pixelEraser;
                    binding.inkView.cancelGesture();
                    binding.inkView.setEraserStyle(pixelEraser, LocalInkView.ERASER_RADIUS * 2);
                    Toast.makeText(this, pixelEraser ? R.string.board_pixel_erase
                            : R.string.board_whole_erase, Toast.LENGTH_SHORT).show();
                }
                case 5 -> refreshPages(true);
                default -> { return false; }
            }
            return true;
        });
        menu.show();
    }

    private void renameBoard() {
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(files.title());
        name.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle(R.string.board_rename).setView(name)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty()) return;
                    runFileAction(() -> {
                        files.rename(title);
                        return null;
                    }, ignored -> showPages(false));
                }).show();
    }

    private void changePages(Callable<BoardFiles.Addition> change) {
        if (Boolean.TRUE.equals(board.observeSubmitting().getValue()) || !board.failedStrokeDrafts().isEmpty()) {
            Toast.makeText(this, R.string.board_finish_drafts, Toast.LENGTH_SHORT).show();
            return;
        }
        runFileAction(change, added -> updatePages(added.pages(), added.firstPageId(), true));
    }

    private void refreshPages(boolean notifyFailure) {
        fileWorker.execute(() -> {
            try {
                List<BoardFiles.Page> refreshed = files.refreshPages();
                runOnUiThread(() -> {
                    if (!isDestroyed()) updatePages(refreshed, activePage.id(), false);
                });
            } catch (Exception error) {
                android.util.Log.w("LocalBoardActivity", "Cannot refresh board pages", error);
                if (notifyFailure) runOnUiThread(this::fileFailure);
            }
        });
    }

    private <T> void runFileAction(Callable<T> action, Consumer<T> success) {
        if (fileBusy) return;
        binding.inkView.cancelGesture();
        fileBusy = true;
        updateBoardControls(board);
        fileWorker.execute(() -> {
            try {
                T result = action.call();
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    fileBusy = false;
                    updateBoardControls(board);
                    success.accept(result);
                });
            } catch (Exception error) {
                android.util.Log.w("LocalBoardActivity", "Board file operation failed", error);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    fileBusy = false;
                    updateBoardControls(board);
                    fileFailure();
                });
            }
        });
    }

    private void fileFailure() {
        if (!isDestroyed()) Toast.makeText(this, R.string.board_file_failed, Toast.LENGTH_SHORT).show();
    }

    private void chooseExport() {
        String[] formats = {"png", "jpg", "pdf"};
        String[] types = {"image/png", "image/jpeg", "application/pdf"};
        new AlertDialog.Builder(this).setTitle(R.string.board_export)
                .setItems(new String[]{"PNG", "JPG", "PDF"}, (dialog, index) -> {
                    exportFormat = formats[index];
                    Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(types[index])
                            .putExtra(Intent.EXTRA_TITLE, roomCode + "-" + (findPage(activePage.id()) + 1)
                                    + "." + exportFormat);
                    exportPicker.launch(create);
                }).show();
    }

    private void exportTo(Uri uri) {
        if (uri == null || exportFormat == null || fileBusy) return;
        String format = exportFormat;
        Bitmap image = binding.inkView.exportBoard();
        runFileAction(() -> {
            try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                if (output == null) throw new IOException("Cannot open export destination");
                writeExport(image, format, output);
            } finally {
                image.recycle();
            }
            return null;
        }, ignored -> Toast.makeText(this, R.string.board_exported, Toast.LENGTH_SHORT).show());
    }

    static void writeExport(Bitmap image, String format, OutputStream output) throws IOException {
        if ("pdf".equals(format)) {
            PdfDocument document = new PdfDocument();
            try {
                PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(
                        image.getWidth(), image.getHeight(), 1).create());
                try {
                    page.getCanvas().drawBitmap(image, 0, 0, null);
                } finally {
                    document.finishPage(page);
                }
                document.writeTo(output);
            } finally {
                document.close();
            }
            return;
        }
        Bitmap.CompressFormat encoding = "jpg".equals(format)
                ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
        if (!image.compress(encoding, 100, output)) throw new IOException("Cannot write board image");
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
        boolean ready = state.connectionState() == ConnectionState.READY;
        if (ready && !connectionReady) refreshPages(false);
        connectionReady = ready;
    }

    private void updateBoardControls(LocalBoardModel board) {
        var snapshot = board.observeBoard().getValue();
        boolean busy = Boolean.TRUE.equals(board.observeSubmitting().getValue());
        boolean initialized = snapshot != null && snapshot.initialized();
        boolean eraserEnabled = binding.eraser.isChecked();
        binding.eraser.setEnabled(initialized && !board.isEraseInProgress());
        binding.penColor.setEnabled(!eraserEnabled);
        binding.penWidth.setEnabled(!eraserEnabled);
        binding.inkView.setEnabled(initialized && !fileBusy && !browsing && !board.isEraseInProgress()
                && (!eraserEnabled || !busy));
        binding.undoStroke.setEnabled(!busy && !fileBusy && initialized && snapshot.strokeCount() > 0);
        binding.retryFailedStrokes.setEnabled(!busy && initialized);
        binding.discardFailedStrokes.setEnabled(!busy);
        binding.viewport.setBrowsing(browsing);
        binding.draw.setText(browsing ? R.string.board_draw : R.string.board_browse);
        int page = findPage(activePage.id());
        boolean canChangePage = !fileBusy && !busy && board.failedStrokeDrafts().isEmpty();
        binding.previousPage.setEnabled(canChangePage && page > 0);
        binding.nextPage.setEnabled(canChangePage && page < pages.size() - 1);
        binding.addBlankPage.setEnabled(canChangePage);
        binding.boardFileActions.setEnabled(!fileBusy);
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
