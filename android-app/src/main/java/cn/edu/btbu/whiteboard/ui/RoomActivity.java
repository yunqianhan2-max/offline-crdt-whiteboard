package cn.edu.btbu.whiteboard.ui;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import cn.edu.btbu.whiteboard.R;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.core.BoardObject;
import cn.edu.btbu.whiteboard.data.FreeBoardRepository;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.FreeBoardEntity;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import cn.edu.btbu.whiteboard.data.model.BoardSnapshot;

public final class RoomActivity extends ComponentActivity {
    static final String EXTRA_ROOM_CODE = "cn.edu.btbu.whiteboard.ROOM_CODE";
    static final String EXTRA_ROOM_ID = "cn.edu.btbu.whiteboard.LOCAL_ROOM_ID";
    static final String EXTRA_ONLINE_ROOM = "cn.edu.btbu.whiteboard.ONLINE_ROOM";
    private static final java.util.concurrent.ExecutorService PREVIEWS = Executors.newSingleThreadExecutor();
    private final android.util.LruCache<String, Bitmap> previews = new android.util.LruCache<>(28);
    private final List<FreeBoardEntity> freeBoards = new ArrayList<>();
    private final List<RoomEntity> rooms = new ArrayList<>();
    private BoardChrome ui;
    private WhiteboardApp app;
    private FreeBoardRepository repository;
    private RoomEntryModel entry;
    private LinearLayout content, nav;
    private TextView profile, message;
    private ProgressBar progress;
    private EditText search;
    private LinearLayout collection;
    private int page, filter;
    private boolean listMode, working, onlineBusy, freeLoaded, roomsLoaded, resetAvailable;
    private boolean openingBoard;
    private String query = "", entryError;
    private final ActivityResultLauncher<Intent> editProfile =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> refreshProfile());

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        ui = new BoardChrome(this);
        app = WhiteboardApp.from(this);
        repository = new FreeBoardRepository(app.database());
        entry = new ViewModelProvider(this).get(RoomEntryModel.class);
        if (saved != null) {
            page = saved.getInt("page");
            filter = saved.getInt("filter");
            query = saved.getString("query", "");
        }
        listMode = getPreferences(MODE_PRIVATE).getBoolean("list", false);
        build();
        app.database().freeBoardDao().observeBoards().observe(this, result -> {
            freeBoards.clear();
            freeBoards.addAll(result);
            freeLoaded = true;
            renderCards();
        });
        entry.observeCachedRooms(app.database()).observe(this, result -> {
            rooms.clear();
            for (RoomEntity room : result) if (room.roomCode != null) rooms.add(room);
            roomsLoaded = true;
            renderCards();
        });
        entry.loading().observe(this, busy -> {
            onlineBusy = Boolean.TRUE.equals(busy);
            if (onlineBusy) {
                entryError = null;
                resetAvailable = false;
            }
            showMessage();
        });
        entry.result().observe(this, result -> {
            if (result == null) return;
            entry.consumeResult();
            if (result.room != null) openDocument(result.room);
            else {
                entryError = result.apiError == null ? getString(result.errorMessage)
                        : getString(R.string.room_endpoint_error, result.apiError, app.serverBaseUrl());
                resetAvailable = result.online && !WhiteboardApp.DEFAULT_SERVER_BASE_URL.equals(app.serverBaseUrl());
                showMessage();
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("page", page);
        out.putInt("filter", filter);
        out.putString("query", query);
        super.onSaveInstanceState(out);
    }

    @Override protected void onRestart() {
        super.onRestart();
        openingBoard = false;
        previews.evictAll();
        renderCards();
    }

    private void build() {
        LinearLayout root = ui.column();
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(ui.base);
        setContentView(root);
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(8));
        TextView logo = ui.label("C", 23, Color.WHITE, true);
        logo.setGravity(Gravity.CENTER);
        ui.surface(logo, 0xff7766c9, 14, 0);
        header.addView(logo, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        LinearLayout brand = ui.column();
        brand.setPadding(ui.dp(11), 0, 0, 0);
        brand.addView(ui.label("CoBoard", 23, ui.text, true));
        brand.addView(ui.label("我的工作空间", 12, ui.muted, false));
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        profile = ui.action("我的", this::openProfile);
        header.addView(profile);
        refreshProfile();
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(ui.dp(20), ui.dp(7), ui.dp(20), ui.dp(16));
        content = ui.column();
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        nav = ui.row();
        nav.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        ui.surface(nav, ui.card, 12, 3);
        root.addView(nav);
        showPage(page);
    }

    private void refreshProfile() {
        String name = UserProfile.read(this).nickname();
        if (name.isEmpty()) profile.setText("我的");
        else {
            UserProfile user = UserProfile.read(this);
            profile.setText(UserProfile.icon(user.avatar()) + " " + user.nickname());
        }
    }

    private void openProfile() { editProfile.launch(new Intent(this, ProfileActivity.class)); }

    private void showPage(int next) {
        page = next;
        collection = null;
        content.removeAllViews();
        nav.removeAllViews();
        String[] labels = {"首页", "模板", "协作", "我的"};
        String[] icons = {"shape", "note", "pen", "more"};
        for (int i = 0; i < labels.length; i++) {
            int tab = i;
            View item = ui.tool(icons[i], labels[i], () -> showPage(tab));
            item.setSelected(page == i);
            if (page == i) item.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ui.tint));
            nav.addView(item, new LinearLayout.LayoutParams(0, ui.dp(51), 1));
        }
        message = ui.label("", 13, ui.accent, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        if (page == 0) showHome();
        else if (page == 1) showTemplates();
        else if (page == 2) showCollaboration();
        else {
            heading("个人中心", "管理昵称与头像");
            content.addView(ui.action("编辑个人资料", this::openProfile));
            addFeedback();
        }
        showMessage();
        renderCards();
    }

    private void heading(String title, String subtitle) {
        TextView label = ui.label(title, 26, ui.text, true);
        label.setPadding(0, ui.dp(10), 0, ui.dp(3));
        content.addView(label);
        TextView detail = ui.label(subtitle, 14, ui.muted, false);
        detail.setPadding(0, 0, 0, ui.dp(14));
        content.addView(detail);
    }

    private void showHome() {
        search = new EditText(this);
        search.setSingleLine();
        search.setTextSize(15);
        search.setTextColor(ui.text);
        search.setHintTextColor(ui.muted);
        search.setHint("搜索白板");
        search.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        search.setBackground(ui.rounded(ui.card, 15));
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString();
                renderCards();
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        content.addView(search, new LinearLayout.LayoutParams(-1, ui.dp(48)));
        quickPair("＋  创建白板", "自由画布或文档批注", this::chooseMode,
                "加入房间", "使用六位协作码", () -> askCode(true));
        addFeedback();

        LinearLayout bar = ui.row();
        TextView title = ui.label("白板", 22, ui.text, true);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(ui.action(listMode ? "网格" : "列表", () -> {
            listMode = !listMode;
            getPreferences(MODE_PRIVATE).edit().putBoolean("list", listMode).apply();
            showPage(0);
        }));
        content.addView(bar);
        LinearLayout chips = ui.row();
        String[] names = {"最近", "本地", "联网", "收藏"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            TextView chip = ui.action(names[i], () -> {
                filter = index;
                showPage(0);
            });
            chip.setMinHeight(ui.dp(42));
            chip.setTextColor(filter == i ? ui.accent : ui.muted);
            ui.clickable(chip, filter == i ? ui.tint : ui.card, 12, () -> {
                filter = index;
                showPage(0);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ui.dp(42), 1);
            if (i != 0) params.setMarginStart(ui.dp(6));
            chips.addView(chip, params);
        }
        content.addView(chips);
        collection = ui.column();
        content.addView(collection);
    }

    private void showCollaboration() {
        heading("协作房间", "创建房间或从房间码加入");
        quickPair("创建联网房间", "开启实时笔迹协作", () -> entry.openOnline(app.database(), app.roomApi()::createRoom),
                "加入房间", "输入协作码", () -> askCode(true));
        addFeedback();
        TextView title = ui.label("最近协作", 19, ui.text, true);
        title.setPadding(0, ui.dp(14), 0, ui.dp(4));
        content.addView(title);
        collection = ui.column();
        content.addView(collection);
    }

    private void showTemplates() {
        heading("模板中心", "从一张可编辑的白板开始");
        for (int i = 0; i < BoardTemplates.NAMES.length; i++) {
            int template = i;
            LinearLayout card = ui.column();
            card.setPadding(ui.dp(13), ui.dp(12), ui.dp(13), ui.dp(12));
            ui.clickable(card, ui.card, 16, () -> createFree(template));
            ImageView preview = new ImageView(this);
            preview.setScaleType(ImageView.ScaleType.FIT_XY);
            preview.setBackground(ui.rounded(ui.tint, 12));
            preview.setClipToOutline(true);
            card.addView(preview, new LinearLayout.LayoutParams(-1, ui.dp(114)));
            templateThumbnail(template, preview);
            TextView title = ui.label(BoardTemplates.NAMES[i], 17, ui.text, true);
            title.setPadding(0, ui.dp(8), 0, ui.dp(2));
            card.addView(title);
            card.addView(ui.label(BoardTemplates.DESCRIPTIONS[i], 13, ui.muted, false));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = ui.dp(10);
            content.addView(card, params);
        }
        addFeedback();
    }

    private void quickPair(String left, String leftDetail, Runnable a, String right, String rightDetail, Runnable b) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(12), 0, ui.dp(8));
        row.addView(quick(left, leftDetail, true, a), new LinearLayout.LayoutParams(0, ui.dp(78), 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ui.dp(78), 1);
        params.setMarginStart(ui.dp(9));
        row.addView(quick(right, rightDetail, false, b), params);
        content.addView(row);
    }

    private View quick(String title, String detail, boolean primary, Runnable action) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(ui.dp(12), 0, ui.dp(8), 0);
        ui.clickable(box, primary ? 0xff6652b9 : ui.tint, 17, action);
        box.addView(ui.label(title, 15, primary ? Color.WHITE : ui.text, true));
        box.addView(ui.label(detail, 11, primary ? 0xffeee6ff : ui.muted, false));
        return box;
    }

    private void addFeedback() {
        content.addView(progress, new LinearLayout.LayoutParams(-1, ui.dp(4)));
        content.addView(message);
    }

    private void showMessage() {
        if (message == null) return;
        progress.setVisibility(working || onlineBusy ? View.VISIBLE : View.GONE);
        message.setText(entryError == null ? "" : entryError
                + (resetAvailable ? "  ·  恢复默认服务" : ""));
        message.setVisibility(entryError == null ? View.GONE : View.VISIBLE);
        message.setOnClickListener(resetAvailable ? view -> {
            app.resetServerBaseUrl();
            entryError = null;
            resetAvailable = false;
            showMessage();
        } : null);
    }

    private void renderCards() {
        if (collection == null) return;
        collection.removeAllViews();
        if (!freeLoaded || !roomsLoaded) {
            empty("正在加载白板…");
            return;
        }
        String needle = page == 0 ? query.trim().toLowerCase(Locale.ROOT) : "";
        List<Card> cards = new ArrayList<>();
        if (page == 0 && filter != 2) {
            for (FreeBoardEntity board : freeBoards) {
                if ((filter != 3 || board.favorite) && board.title.toLowerCase(Locale.ROOT).contains(needle)) {
                    cards.add(new Card(board));
                }
            }
        }
        if (filter != 3 || page == 2) {
            for (RoomEntity room : rooms) {
                boolean online = isOnline(room);
                if (page == 2 && !online || page == 0 && (filter == 1 && online || filter == 2 && !online)) continue;
                String name = BoardFiles.title(this, room.roomId, room.lastOpenedAt);
                if (name.toLowerCase(Locale.ROOT).contains(needle) || room.roomCode.toLowerCase(Locale.ROOT).contains(needle)) {
                    cards.add(new Card(room, name));
                }
            }
        }
        cards.sort(Comparator.comparingLong((Card card) -> card.lastOpened).reversed());
        if (cards.isEmpty()) {
            empty(!needle.isEmpty() ? "没有找到匹配的白板" : page == 2 ? "还没有协作记录"
                    : filter == 3 ? "收藏的白板会显示在这里" : "创建白板，或从模板开始");
            return;
        }
        boolean compact = listMode || page == 2 || getResources().getConfiguration().screenWidthDp < 330;
        for (int i = 0; i < cards.size();) {
            LinearLayout row = ui.row();
            row.setGravity(Gravity.TOP);
            int columns = compact ? 1 : 2;
            for (int column = 0; column < columns; column++) {
                View card = i < cards.size() ? card(cards.get(i++), compact) : new View(this);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                if (column != 0) params.setMarginStart(ui.dp(9));
                row.addView(card, params);
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = ui.dp(9);
            collection.addView(row, params);
        }
    }

    private void empty(String title) {
        TextView view = ui.label(title, 14, ui.muted, false);
        view.setGravity(Gravity.CENTER);
        view.setPadding(ui.dp(12), ui.dp(18), ui.dp(12), ui.dp(18));
        ui.surface(view, ui.card, 16, 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = ui.dp(12);
        collection.addView(view, params);
    }

    private View card(Card data, boolean compact) {
        LinearLayout card = compact ? ui.row() : ui.column();
        card.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        ui.clickable(card, ui.card, 15, () -> {
            if (data.board != null) openFree(data.board.boardId);
            else openDocument(data.room);
        });
        if (data.board != null) {
            ImageView preview = new ImageView(this);
            preview.setScaleType(ImageView.ScaleType.FIT_XY);
            preview.setBackground(ui.rounded(ui.tint, 11));
            preview.setClipToOutline(true);
            card.addView(preview, new LinearLayout.LayoutParams(compact ? ui.dp(102) : -1, ui.dp(compact ? 64 : 97)));
            thumbnail(data.board, preview);
        } else {
            String icon = isOnline(data.room) ? "联网房间" : "文档批注";
            TextView badge = ui.label(icon, 13, ui.accent, true);
            badge.setGravity(Gravity.CENTER);
            ui.surface(badge, ui.tint, 11, 0);
            FrameLayout preview = new FrameLayout(this);
            preview.addView(badge, new FrameLayout.LayoutParams(-1, -1));
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.addView(image, new FrameLayout.LayoutParams(-1, -1));
            card.addView(preview, new LinearLayout.LayoutParams(compact ? ui.dp(102) : -1, ui.dp(compact ? 64 : 97)));
            documentThumbnail(data.room, image);
        }
        LinearLayout details = ui.row();
        details.setPadding(ui.dp(6), 0, 0, 0);
        LinearLayout info = ui.column();
        TextView name = ui.label(data.title, 15, ui.text, true);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);
        info.addView(ui.label(DateUtils.getRelativeTimeSpanString(data.lastOpened,
                System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS), 11, ui.muted, false));
        details.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        String label = data.board != null && data.board.favorite ? "★" : "⋯";
        TextView menu = ui.action(label, () -> cardMenu(data));
        menu.setContentDescription(data.title + "，白板菜单");
        menu.setPadding(0, 0, 0, 0);
        menu.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ui.card));
        details.addView(menu, new LinearLayout.LayoutParams(ui.dp(45), ui.dp(49)));
        card.addView(details, compact ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private void cardMenu(Card card) {
        if (card.board == null) {
            if (isOnline(card.room)) choices("联网房间", new String[]{"打开", "分享房间码"},
                    i -> { if (i == 0) openDocument(card.room); else shareRoom(this, card.room.roomCode); });
            else openDocument(card.room);
            return;
        }
        String id = card.board.boardId;
        choices("白板管理", new String[]{"重命名", card.board.favorite ? "取消收藏" : "收藏", "复制", "删除"},
                i -> {
                    if (i == 0) ask("白板名称", card.title, 80,
                            name -> work(() -> { repository.rename(id, name); return null; }, ignored -> {}));
                    if (i == 1) work(() -> { app.database().freeBoardDao().toggleFavorite(id); return null; }, ignored -> {});
                    if (i == 2) work(() -> repository.duplicate(id), copy -> openFree(copy.boardId));
                    if (i == 3) new AlertDialog.Builder(this).setTitle("删除「" + card.title + "」？")
                            .setMessage("该白板及其对象将从此设备删除。")
                            .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) ->
                                    work(() -> { app.database().freeBoardDao().delete(id); return null; },
                                            ignored -> previews.remove(freePreviewKey(card.board))))
                            .show();
                });
    }

    private static String freePreviewKey(FreeBoardEntity board) {
        return "free:" + board.boardId + ":" + board.lastOpenedAt;
    }

    private void thumbnail(FreeBoardEntity board, ImageView view) {
        preview(freePreviewKey(board), view, () -> repository.load(board.boardId).getVisibleObjects());
    }

    private void documentThumbnail(RoomEntity room, ImageView view) {
        String key = "document:" + room.roomId + ":" + room.lastOpenedAt;
        Bitmap cached = previews.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            view.setBackground(ui.rounded(ui.tint, 11));
            return;
        }
        boolean online = isOnline(room);
        BoardFiles files = new BoardFiles(app, room.roomId, online);
        BoardFiles.Page page = files.cachedPages().get(0);
        LiveData<BoardSnapshot> snapshots = (online ? app.boardRepository() : app.previewRooms().repository())
                .observeBoard(page.id());
        Observer<BoardSnapshot> observer = new Observer<>() {
            @Override public void onChanged(BoardSnapshot snapshot) {
                if (!snapshot.initialized()) return;
                snapshots.removeObserver(this);
                PREVIEWS.execute(() -> {
                    Bitmap pageImage;
                    try { pageImage = files.cachedImage(page); }
                    catch (java.io.IOException failure) { pageImage = null; }
                    Bitmap background = pageImage;
                    runOnUiThread(() -> {
                        try {
                            if (isDestroyed() || !view.isAttachedToWindow()
                                    || background == null && snapshot.strokeCount() == 0) return;
                            LocalInkView renderer = new LocalInkView(RoomActivity.this, null);
                            renderer.setBoardBackground(background);
                            renderer.setStrokes(snapshot.visibleStrokes());
                            Bitmap thumbnail = renderer.renderBoard(256);
                            previews.put(key, thumbnail);
                            view.setImageBitmap(thumbnail);
                            view.setBackground(ui.rounded(ui.tint, 11));
                        } finally {
                            if (background != null) background.recycle();
                        }
                    });
                });
            }
        };
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View attached) {
                snapshots.observe(RoomActivity.this, observer);
            }

            @Override public void onViewDetachedFromWindow(View detached) {
                snapshots.removeObserver(observer);
            }
        });
    }

    private void templateThumbnail(int template, ImageView view) {
        preview("template:" + template, view, () -> {
            String id = "template";
            List<cn.edu.btbu.whiteboard.core.ObjectDelta> operations = new ArrayList<>();
            for (FreeBoardRepository.Edit edit : BoardTemplates.create(template)) {
                operations.add(cn.edu.btbu.whiteboard.core.ObjectDelta.create(id, edit.id,
                        new cn.edu.btbu.whiteboard.core.VersionStamp(operations.size() + 1,
                                "00000000-0000-0000-0000-000000000000"), edit.type, edit.values));
            }
            return cn.edu.btbu.whiteboard.core.MergeEngine.applyObjects(
                    cn.edu.btbu.whiteboard.core.ObjectBoardState.empty(id), operations).getVisibleObjects();
        });
    }

    private void preview(String key, ImageView view, Callable<List<BoardObject>> objects) {
        Bitmap cached = previews.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        PREVIEWS.execute(() -> {
            Bitmap bitmap = previews.get(key);
            try {
                if (bitmap == null) {
                    List<BoardObject> visible = objects.call();
                    bitmap = FreeCanvasView.render(visible, ObjectScene.bounds(visible), 280, 150, true);
                    previews.put(key, bitmap);
                }
                Bitmap ready = bitmap;
                runOnUiThread(() -> view.setImageBitmap(ready));
            } catch (Exception failure) {
                android.util.Log.w("RoomActivity", "白板缩略图生成失败", failure);
            }
        });
    }

    private void chooseMode() {
        choices("创建白板", new String[]{"自由画布", "文档批注", "联网白板", "按码打开本地文档"}, mode -> {
            if (mode == 0) createFree(-1);
            else if (mode == 1) entry.open(app.previewRooms().localRooms()::create);
            else if (mode == 2) entry.openOnline(app.database(), app.roomApi()::createRoom);
            else askCode(false);
        });
    }

    private void createFree(int template) {
        if (working || onlineBusy) return;
        String title = template < 0 ? "未命名白板" : BoardTemplates.NAMES[template];
        ask("白板名称", title, 80, name -> work(() ->
                repository.create(name, template < 0 ? Collections.emptyList() : BoardTemplates.create(template)),
                board -> openFree(board.boardId)));
    }

    private void askCode(boolean online) {
        if (working || onlineBusy) return;
        ask("输入六位房间码", "", 6, code -> {
            if (online) entry.openOnline(app.database(), callback -> app.roomApi().findByCode(code, callback));
            else entry.open(() -> app.previewRooms().localRooms().findOpenable(code));
        });
    }

    private void ask(String title, String initial, int length, java.util.function.Consumer<String> apply) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        input.setText(initial);
        input.selectAll();
        input.setHint(title);
        LinearLayout wrapper = ui.column();
        wrapper.setPadding(ui.dp(20), 0, ui.dp(20), 0);
        wrapper.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(wrapper)
                .setNegativeButton("取消", null).setPositiveButton("确定", null).create();
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (value.isEmpty()) input.setError("请输入内容");
            else {
                dialog.dismiss();
                apply.accept(value);
            }
        });
    }

    private void choices(String title, String[] options, java.util.function.IntConsumer select) {
        new AlertDialog.Builder(this).setTitle(title).setItems(options, (dialog, which) -> select.accept(which)).show();
    }

    private void openFree(String id) {
        if (openingBoard) return;
        openingBoard = true;
        startActivity(new Intent(this, FreeBoardActivity.class).putExtra(FreeBoardActivity.EXTRA_ID, id));
    }

    private static boolean isOnline(RoomEntity room) {
        return !room.roomId.startsWith("local:");
    }

    private void openDocument(RoomEntity room) {
        if (openingBoard) return;
        openingBoard = true;
        BoardFiles.title(this, room.roomId, room.lastOpenedAt);
        startActivity(new Intent(this, LocalBoardActivity.class)
                .putExtra(EXTRA_ROOM_CODE, room.roomCode)
                .putExtra(EXTRA_ROOM_ID, room.roomId)
                .putExtra(EXTRA_ONLINE_ROOM, isOnline(room)));
    }

    static void shareRoom(ComponentActivity host, String code) {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "在 CoBoard 加入协作房间，房间码 " + code);
        host.startActivity(Intent.createChooser(intent, "分享房间码"));
    }

    private <T> void work(Callable<T> operation, java.util.function.Consumer<T> done) {
        if (working || onlineBusy) return;
        working = true;
        entryError = null;
        resetAvailable = false;
        showMessage();
        BoardDatabase.WRITE_EXECUTOR.execute(() -> {
            try {
                T value = operation.call();
                runOnUiThread(() -> {
                    working = false;
                    if (!isFinishing() && !isDestroyed()) done.accept(value);
                    showMessage();
                });
            } catch (Exception failure) {
                android.util.Log.w("RoomActivity", "工作空间操作失败", failure);
                runOnUiThread(() -> {
                    working = false;
                    entryError = "操作失败，请重试";
                    showMessage();
                });
            }
        });
    }

    private static final class Card {
        final FreeBoardEntity board;
        final RoomEntity room;
        final String title;
        final long lastOpened;

        Card(FreeBoardEntity board) {
            this.board = board;
            room = null;
            title = board.title;
            lastOpened = board.lastOpenedAt;
        }

        Card(RoomEntity room, String title) {
            board = null;
            this.room = room;
            this.title = title;
            lastOpened = room.lastOpenedAt;
        }
    }
}
