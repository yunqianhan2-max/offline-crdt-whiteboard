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
import androidx.activity.OnBackPressedCallback;
import androidx.lifecycle.ViewModelProvider;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.data.model.ConnectionState;
import cn.edu.btbu.whiteboard.data.model.RoomUiState;
import cn.edu.btbu.whiteboard.databinding.ActivityLocalBoardBinding;

public final class LocalBoardActivity extends ComponentActivity {
    private int penColor = Color.rgb(16, 28, 44);
    private float penWidth = 6f;
    private float eraserDiameter = 36f;
    private boolean pixel;
    private BoardFiles files;
    private BoardChrome chrome;
    private final ExecutorService thumbnails = Executors.newSingleThreadExecutor();
    private final Runnable hideArrival = () -> this.binding.arrivalBanner.setVisibility(View.GONE);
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

        chrome = new BoardChrome(this);
        binding = ActivityLocalBoardBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        BoardChrome.insets(this, binding.getRoot(), online ? binding.onlineHeader : binding.legacyHeader,
                online ? binding.onlineFooter : binding.getRoot());
        binding.pageNumber.setMinWidth(chrome.dp(48));
        binding.pageNumber.setMinHeight(chrome.dp(48));
        binding.pageNumber.setPadding(chrome.dp(10), 0, chrome.dp(10), 0);
        binding.pageNumber.setTextColor(chrome.accent);
        binding.pageNumber.setElevation(chrome.dp(3));
        chrome.clickable(binding.pageNumber, chrome.card, 12, this::onlinePages);
        binding.arrivalBanner.setTextColor(chrome.text);
        binding.arrivalBanner.setPadding(chrome.dp(12), chrome.dp(8), chrome.dp(12), chrome.dp(8));
        chrome.surface(binding.arrivalBanner, chrome.tint, 12, 5);
        if (!online) {
            chrome.surface(binding.toolPanel, chrome.card, 14, 4);
            chrome.surface(binding.submitBanner, chrome.card, 12, 3);
            binding.boardTitle.setMinHeight(chrome.dp(48));
            binding.boardTitle.setGravity(android.view.Gravity.CENTER_VERTICAL);
            binding.boardTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_edit, 0);
            chrome.clickable(binding.boardTitle, chrome.base, 12, this::rename);
        }

        files = new BoardFiles(app, roomId, online);
        connectedRoom = online;
        if (online) app.rememberRoomCode(roomId, roomCode);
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
        binding.roomActions.setVisibility(online ? View.VISIBLE : View.GONE);
        binding.roomActions.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, v);
            menu.getMenu().add(getString(R.string.share_room_code)).setOnMenuItemClickListener(item -> {
                RoomActivity.shareRoom(this, roomCode);
                return true;
            });
            menu.getMenu().add(getString(R.string.add_shared_blank_page)).setOnMenuItemClickListener(item -> binding.addBlankPage.performClick());
            menu.getMenu().add(getString(R.string.rename_room)).setOnMenuItemClickListener(item -> binding.rename.performClick());
            menu.getMenu().add(getString(R.string.import_image_pdf)).setOnMenuItemClickListener(item -> binding.addFile.performClick());
            menu.getMenu().add(getString(R.string.export_file)).setOnMenuItemClickListener(item -> {
                if (binding.export.isEnabled()) binding.export.performClick();
                else toast(getString(R.string.wait_board_ready));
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
                                if (image != null) {
                                    view.setAlpha(0.65f);
                                    view.animate().alpha(1f).setDuration(160).start();
                                }
                                view.setTag(page);
                            } else if (image != null) {
                                image.recycle();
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
            board.bind(app.boardRepository(), selectedPageId, () -> app.createSyncClient(roomId),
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
        List<BoardFiles.Page> choices = new java.util.ArrayList<>(pages);
        ListView list = new ListView(this);
        List<Future<?>> requests = new java.util.ArrayList<>();
        list.setDividerHeight(0);
        list.setRecyclerListener(view -> {
            Future<?> request = (Future<?>) view.getTag();
            if (request != null) {
                request.cancel(false);
                requests.remove(request);
            }
            view.setTag(null);
        });
        list.setAdapter(new BaseAdapter() {
            private final android.util.LruCache<BoardFiles.Page, Bitmap> cache = new android.util.LruCache<>(30);
            @Override public int getCount() { return choices.size(); }
            @Override public BoardFiles.Page getItem(int index) { return choices.get(index); }
            @Override public long getItemId(int index) { return index; }

            @Override public View getView(int index, View recycled, android.view.ViewGroup parent) {
                BoardFiles.Page page = getItem(index);
                LinearLayout row = recycled == null ? pageRow() : (LinearLayout) recycled;
                ImageView image = (ImageView) row.getChildAt(0);
                TextView caption = (TextView) row.getChildAt(1);
                boolean current = page.id().equals(selectedPageId);
                caption.setText(getString(current ? R.string.current_board_page : R.string.board_page, index + 1));
                row.setBackground(chrome.rounded(current ? chrome.tint : chrome.card, 12));
                image.setImageBitmap(cache.get(page));
                image.setTag(page);
                if (image.getDrawable() == null) {
                    Future<?> request = thumbnails.submit(() -> {
                        try {
                            Bitmap bitmap = files.thumbnail(page);
                            if (bitmap != null) runOnUiThread(() -> {
                                cache.put(page, bitmap);
                                if (page.equals(image.getTag())) image.setImageBitmap(bitmap);
                            });
                        } catch (IOException ex) {
                            android.util.Log.d("BoardFiles", "Page thumbnail unavailable", ex);
                        }
                    });
                    row.setTag(request);
                    requests.add(request);
                }
                return row;
            }

            private LinearLayout pageRow() {
                LinearLayout row = chrome.row();
                row.setPadding(chrome.dp(12), chrome.dp(6), chrome.dp(12), chrome.dp(6));
                ImageView preview = new ImageView(LocalBoardActivity.this);
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                preview.setBackground(chrome.rounded(chrome.base, 8));
                row.addView(preview, new LinearLayout.LayoutParams(chrome.dp(64), chrome.dp(64)));
                TextView caption = chrome.label("", 16, chrome.text, true);
                caption.setPadding(chrome.dp(12), 0, 0, 0);
                row.addView(caption, new LinearLayout.LayoutParams(0, -2, 1));
                return row;
            }
        });
        list.setSelection(Math.max(indexOfPage(selectedPageId) - 1, 0));
        LinearLayout sheet = chrome.column();
        sheet.setPadding(chrome.dp(12), chrome.dp(8), chrome.dp(12), chrome.dp(12));
        chrome.surface(sheet, chrome.card, 18, 0);
        LinearLayout heading = chrome.row();
        heading.addView(chrome.label(getString(R.string.board_pages), 18, chrome.text, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        sheet.addView(heading);
        sheet.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        heading.addView(chrome.action(getString(android.R.string.cancel), dialog::dismiss));
        dialog.setContentView(sheet);
        dialog.setOnDismissListener(ignored -> requests.forEach(request -> request.cancel(false)));
        dialog.show();
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(android.view.Gravity.BOTTOM);
            window.setWindowAnimations(R.style.RoomSheetMotion);
            window.setLayout(-1, Math.min(binding.getRoot().getHeight() * 2 / 3, chrome.dp(520)));
        }
        list.setOnItemClickListener((parent, row, index, id) -> {
            int target = indexOfPage(choices.get(index).id());
            if (target >= 0 && canChangePages()) {
                dialog.dismiss();
                updatePages(pages, pages.get(target).id());
                binding.viewport.jumpTo(target);
            }
        });
    }

    void showFailedDrafts() {
        String page = selectedPageId;
        var repository = WhiteboardApp.from(this).boardRepository();
        var source = repository.observeFailedDrafts(page);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.failed_drafts_title)
                .setMessage(getString(R.string.failed_drafts_loading))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.failed_drafts_clear, null).create();
        androidx.lifecycle.Observer<List<cn.edu.btbu.whiteboard.data.model.FailedDraft>> observer = drafts -> {
            List<String> reasons = new java.util.ArrayList<>();
            for (var draft : drafts) {
                reasons.add(getString(R.string.failed_draft_reason, reasons.size() + 1, draft.reason(), draft.code()));
            }
            dialog.setMessage(reasons.isEmpty() ? getString(R.string.failed_drafts_empty)
                    : android.text.TextUtils.join("\n", reasons));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!reasons.isEmpty());
        };
        dialog.setOnDismissListener(ignored -> source.removeObserver(observer));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view ->
                new AlertDialog.Builder(this).setMessage(R.string.failed_drafts_clear_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.failed_drafts_clear, (confirm, which) ->
                                work(() -> repository.clearFailedDrafts(page))).show());
        source.observe(this, observer);
    }

    private void setMode(boolean browse, boolean erase) {
        browsing = browse;
        binding.viewport.setBrowsing(browse);
        binding.inkView.setEraserEnabled(erase);
        binding.eraser.setChecked(erase);
        binding.tools.setText(browse ? getString(R.string.browse_menu) : erase ? getString(R.string.eraser_menu) : getString(R.string.pen_menu));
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
            String[] labels = {getString(R.string.red), getString(R.string.green), getString(R.string.blue)};
            for (int i = 0; i < rgb.length; i++) {
                final int channel = i;
                slider(box, labels[i], 0, 255, rgb[i], value -> {
                    rgb[channel] = value;
                    preview.run();
                });
            }
            new AlertDialog.Builder(this).setTitle(getString(R.string.choose_pen_color)).setView(box)
                    .setPositiveButton(getString(android.R.string.ok), (d,w) -> {
                        penColor = Color.rgb(rgb[0], rgb[1], rgb[2]);
                        applyTools();
                    }).setNegativeButton(getString(android.R.string.cancel), null).show();
        });
        binding.penWidth.setOnClickListener(v -> {
            LinearLayout box = panel();
            slider(box, getString(R.string.pen_width), 1, 100, (int) penWidth, value -> { penWidth = value; applyTools(); });
            new AlertDialog.Builder(this).setTitle(getString(R.string.ink_width)).setView(box).setPositiveButton(getString(R.string.done), null).show();
        });
        binding.eraserSettings.setOnClickListener(v -> {
            LinearLayout box = panel();
            RadioGroup modes = new RadioGroup(this);
            RadioButton whole = new RadioButton(this), area = new RadioButton(this);
            whole.setText(getString(R.string.stroke_eraser)); area.setText(getString(R.string.pixel_eraser));
            modes.addView(whole); modes.addView(area); box.addView(modes);
            modes.check(pixel ? area.getId() : whole.getId());
            modes.setOnCheckedChangeListener((group,id) -> { pixel = id == area.getId(); applyTools(); });
            slider(box, getString(R.string.eraser_diameter), 1, 200, (int) eraserDiameter, value -> { eraserDiameter = value; applyTools(); });
            new AlertDialog.Builder(this).setTitle(getString(R.string.eraser_settings)).setView(box)
                    .setPositiveButton(getString(R.string.use_eraser), (d,w) -> binding.eraser.setChecked(true)).show();
        });
    }

    private void applyTools() {
        binding.inkView.setPenStyle(penColor, penWidth);
        binding.inkView.setEraserStyle(pixel, eraserDiameter);
        binding.penWidth.setText(getString(R.string.width_value, (int) penWidth));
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
        worker.execute(files::cleanupUnusedPages);
        if (!changingPages) updatePages(files.cachedPages(), selectedPageId);
        if (onlineEditor != null) onlineEditor.start();
        if (connectedRoom) {
            board.onRoomNotice(this::onRoomNotice);
            onRoomNotice("RESYNC");
        }
    }

    private void onRoomNotice(String notice) {
        if ("RESYNC".equals(notice) || "OBJECTS_CHANGED".equals(notice)) {
            if (onlineEditor != null) onlineEditor.refreshSharedObjects();
        }
        if ("RESYNC".equals(notice) || "PAGES_CHANGED".equals(notice) || "ROOM_META_CHANGED".equals(notice)) {
            if (polling != null) polling.cancel(false);
            polling = worker.schedule(this::refreshPages, 100, TimeUnit.MILLISECONDS);
        }
        if ("RESYNC".equals(notice) || "VISITS_CHANGED".equals(notice)) {
            UserProfile profile = UserProfile.read(this);
            if (!profile.nickname().isEmpty()) {
                if (visitPolling != null) visitPolling.cancel(false);
                visitPolling = visitWorker.schedule(() -> pollVisits(profile), 100, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void refreshPages() {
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
                    binding.arrivalBanner.setVisibility(View.VISIBLE);
                    binding.arrivalBanner.setText(getString(R.string.room_arrival,
                            android.text.TextUtils.join("、", names)));
                    binding.arrivalBanner.removeCallbacks(hideArrival);
                    binding.arrivalBanner.postDelayed(hideArrival, 2000);
                }
            });
        } catch (Exception ex) {
            android.util.Log.d("RoomVisits", "Will retry room presence", ex);
        }
    }

    @Override protected void onStop() {
        if (board != null) board.onRoomNotice(null);
        if (onlineEditor != null) onlineEditor.stop();
        if (files != null) files.removePageObserver(pageObserver);
        if (polling != null) polling.cancel(false);
        if (visitPolling != null) visitPolling.cancel(false);
        if (binding != null) {
            binding.arrivalBanner.removeCallbacks(hideArrival);
            hideArrival.run();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (onlineEditor != null) onlineEditor.close();
        for (Runnable cleanup : previewCleanup.values()) cleanup.run();
        previewCleanup.clear();
        worker.shutdown();
        visitWorker.shutdownNow();
        thumbnails.shutdownNow();
        super.onDestroy();
    }

    private interface FileAction { void run() throws Exception; }
    private void work(FileAction action) {
        worker.execute(() -> {
            try { action.run(); }
            catch (Exception ex) { toast(getString(R.string.file_action_failed, ex.getLocalizedMessage())); }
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
        new AlertDialog.Builder(this).setTitle(getString(R.string.canvas_name)).setView(input)
                .setPositiveButton(getString(R.string.save), (d,w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) { toast(getString(R.string.canvas_name_required)); return; }
                    work(() -> {
                        files.rename(name);
                        runOnUiThread(this::showTitle);
                    });
                }).setNegativeButton(getString(android.R.string.cancel), null).show();
    }

    private void openFile(Uri uri) {
        if (uri == null) return;
        changePages(() -> files.importFile(uri, percent -> runOnUiThread(() -> {
            if (!isDestroyed() && onlineEditor != null) onlineEditor.upload(percent);
        })), true);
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
            if (onlineEditor != null) onlineEditor.background(false);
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
        binding.pageNumber.setEnabled(!changingPages);
        binding.pageNumber.setContentDescription(getString(R.string.board_page_picker_description, pageNumber));
        binding.viewport.setPages(pages, index);
        binding.addBlankPage.setEnabled(!changingPages);
        binding.addFile.setEnabled(!changingPages);
        if (!page.equals(displayedBackground) && !page.equals(loadingBackground)) loadPageBackground(page);
    }

    private void loadPageBackground(BoardFiles.Page page) {
        loadingBackground = page;
        if (onlineEditor != null && !page.revision().equals("0")) onlineEditor.background(true);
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
                        if (onlineEditor != null) onlineEditor.background(false);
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
        if (browseResult && onlineEditor != null) onlineEditor.upload(-1);
        binding.inkView.cancelGesture();
        updatePages(pages, selectedPageId);
        updateBoardControls(board);
        worker.execute(() -> {
            BoardFiles.Addition addition = null;
            try {
                addition = action.call();
            } catch (Exception ex) {
                toast(getString(R.string.file_action_failed, ex.getLocalizedMessage()));
            } finally {
                BoardFiles.Addition result = addition;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    changingPages = false;
                    if (onlineEditor != null) onlineEditor.upload(null);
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
        String[] options = connectedRoom ? new String[]{getString(R.string.export_page_pdf), getString(R.string.export_page_png), getString(R.string.export_page_jpg), getString(R.string.export_room_pdf)}
                : new String[]{getString(R.string.export_page_pdf), getString(R.string.export_page_png), getString(R.string.export_page_jpg)};
        String[] mime = {"application/pdf", "image/png", "image/jpeg", "application/pdf"};
        new AlertDialog.Builder(this).setTitle(getString(R.string.export_canvas)).setItems(options, (d,i) -> {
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
            if (wholeRoom) toast(getString(R.string.export_room_preparing));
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
            if (source == null) throw new IOException(getString(R.string.export_canvas_again));
            try (java.io.FileInputStream input = new java.io.FileInputStream(source);
                 OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException(getString(R.string.export_target_error));
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
            } finally {
                source.delete();
            }
            toast(getString(R.string.canvas_exported));
        });
    }
}
