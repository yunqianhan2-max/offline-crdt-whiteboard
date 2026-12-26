package cn.edu.btbu.whiteboard.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import cn.edu.btbu.whiteboard.WhiteboardApp;
import cn.edu.btbu.whiteboard.sync.RoomAccess;
import cn.edu.btbu.whiteboard.data.db.BoardDatabase;
import cn.edu.btbu.whiteboard.data.db.RoomEntity;
import okhttp3.*;
import okio.Buffer;
import okio.BufferedSink;
import okio.ForwardingSink;
import okio.Okio;

import java.util.function.IntConsumer;

final class BoardFiles {
    private static final int SIDE = 1000;
    private static final long MAX_ARCHIVE_BYTES = 64L * 1024 * 1024;
    private static final long MAX_PAGE_BYTES = 5L * 1024 * 1024;
    private static final long ORPHAN_GRACE_MS = TimeUnit.DAYS.toMillis(1);
    private static final MediaType ZIP = MediaType.get("application/zip");

    record Page(String id, String revision) {}
    record Addition(String firstPageId, List<Page> pages) {}

    private final WhiteboardApp app;
    private final String room;
    private final boolean online;
    private final SharedPreferences prefs;

    BoardFiles(WhiteboardApp app, String room, boolean online) {
        this.app = app;
        this.room = room;
        this.online = online;
        prefs = preferences(app);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("board-files", Context.MODE_PRIVATE);
    }

    static String title(Context context, String id, long fallback) {
        SharedPreferences prefs = preferences(context);
        if (!prefs.contains("created:" + id)) prefs.edit().putLong("created:" + id, fallback).apply();
        String date = new SimpleDateFormat("yyyyMMddHHmm", Locale.ROOT)
                .format(new Date(prefs.getLong("created:" + id, fallback)));
        return prefs.getString("name:" + id, date);
    }

    String title() { return title(app, room, System.currentTimeMillis()); }

    void rename(String name) throws Exception {
        if (online) {
            RequestBody body = RequestBody.create(MediaType.get("application/json"),
                    new JSONObject().put("name", name).toString());
            try (Response ignored = execute(request().url(canvas(room).addPathSegment("name").build())
                    .put(body).build())) { }
        }
        prefs.edit().putString("name:" + room, name).apply();
    }

    List<Page> cachedPages() {
        try {
            String value = prefs.getString(pagesKey(), null);
            if (value != null) {
                List<Page> pages = parsePages(new JSONArray(value));
                if (!pages.isEmpty()) return pages;
            }
        } catch (JSONException ex) {
            android.util.Log.w("BoardFiles", "Cannot read saved page list", ex);
        }
        return Collections.singletonList(new Page(room,
                online ? Long.toString(prefs.getLong("revision:" + room, 0)) : "0"));
    }

    String pagesKey() { return "pages:" + room; }

    void observePages(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    void removePageObserver(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }

    List<Page> refreshPages() throws Exception {
        JSONObject meta;
        try (Response response = execute(request().url(canvas(room).build()).build())) {
            meta = new JSONObject(response.body().string());
        }
        prefs.edit().putString("name:" + room, meta.isNull("name") ? null : meta.getString("name"))
                .putLong("created:" + room, meta.getLong("createdAt")).apply();
        Request request = request().url(canvas(room).addPathSegment("pages").build()).build();
        try (Response response = app.httpClient().newCall(request).execute()) {
            if (response.code() == 404) {
                List<Page> known = cachedPages();
                List<Page> pages = known.size() > 1 ? known
                        : Collections.singletonList(new Page(room, meta.getString("revision")));
                storePages(pages);
                return pages;
            }
            requireSuccess(response);
            List<Page> pages = parsePages(new JSONArray(response.body().string()));
            storePages(pages);
            return pages;
        }
    }

    long registerVisit(String visitId, UserProfile profile) throws Exception {
        HttpUrl url = visits().addPathSegment(visitId).build();
        JSONObject member = new JSONObject().put("nickname", profile.nickname()).put("avatar", profile.avatar());
        RequestBody body = RequestBody.create(MediaType.get("application/json"), member.toString());
        try (Response response = execute(request().url(url).put(body).build())) {
            return Long.parseLong(response.body().string());
        }
    }

    JSONArray arrivals(long after) throws Exception {
        HttpUrl url = visits().addQueryParameter("after", Long.toString(after)).build();
        try (Response response = execute(request().url(url).build())) {
            return new JSONArray(response.body().string());
        }
    }

    private HttpUrl.Builder visits() {
        return HttpUrl.get(app.serverBaseUrl()).newBuilder().addPathSegments("api/rooms")
                .addPathSegment(room).addPathSegment("visits");
    }

    void exportSharedPdf(OutputStream out) throws Exception {
        List<Page> manifest = refreshPages();
        android.graphics.pdf.PdfDocument pdf = new android.graphics.pdf.PdfDocument();
        try {
            for (int i = 0; i < manifest.size(); i++) {
                Page page = manifest.get(i);
                HttpUrl url = canvas(page.id()).addPathSegment("snapshot").build();
                cn.edu.btbu.whiteboard.data.model.RoomSnapshot snapshot;
                try (Response response = execute(request().url(url).build())) {
                    snapshot = cn.edu.btbu.whiteboard.sync.ProtocolCodec.decodeSnapshot(response.body().string());
                }
                var visible = new ArrayList<>(snapshot.strokes());
                visible.removeIf(stroke -> snapshot.erasedStrokeIds().contains(stroke.strokeId()));
                visible.sort(cn.edu.btbu.whiteboard.data.model.Stroke.drawingOrder());
                Bitmap bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
                try {
                    android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
                    Bitmap background = loadImage(page);
                    try {
                        InkCanvasRenderer.draw(canvas, background, visible, app.getColor(cn.edu.btbu.whiteboard.R.color.paper));
                    } finally {
                        if (background != null) background.recycle();
                    }
                    drawSharedObjects(page, canvas);
                    var sheet = pdf.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(SIDE, SIDE, i + 1).create());
                    try {
                        sheet.getCanvas().drawBitmap(bitmap, 0, 0, null);
                    } finally { pdf.finishPage(sheet); }
                } finally { bitmap.recycle(); }
            }
            pdf.writeTo(out);
        } finally { pdf.close(); }
    }

    private void drawSharedObjects(Page page, android.graphics.Canvas canvas) throws Exception {
        var state = cn.edu.btbu.whiteboard.core.ObjectBoardState.empty(page.id());
        long cursor = 0;
        boolean more;
        do {
            JSONObject body = new JSONObject().put("cursor", cursor).put("operations", new JSONArray());
            Request request = request().url(canvas(page.id()).addPathSegments("objects/exchange").build())
                    .post(RequestBody.create(MediaType.get("application/json"), body.toString())).build();
            try (Response response = app.httpClient().newCall(request).execute()) {
                // An older deployment can still export its v1 annotation pages.
                if (response.code() == 404 || response.code() == 405) return;
                requireSuccess(response);
                JSONObject exchange = new JSONObject(response.body().string());
                long next = exchange.getLong("cursor");
                more = exchange.getBoolean("more");
                if (next < cursor || more && next == cursor) throw new IOException("对象导出游标无效");
                cursor = next;
                JSONArray rows = exchange.getJSONArray("operations");
                List<cn.edu.btbu.whiteboard.core.ObjectDelta> operations = new ArrayList<>();
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    operations.add(cn.edu.btbu.whiteboard.core.ObjectWireCodec.decode(page.id(),
                            row.getLong("counter"), row.getString("deviceId"), row.getString("payload")));
                }
                state = cn.edu.btbu.whiteboard.core.MergeEngine.applyObjects(state, operations);
            }
        } while (more);
        ObjectScene scene = new ObjectScene();
        for (var object : state.getVisibleObjects()) scene.draw(canvas, object, ObjectScene.bounds(object), false);
    }

    private AtomicFile cachedBackground(Page page) {
        if (page.id().equals(room) && (!online && page.revision().equals("0")
                || online && !page.revision().equals("0")
                && page.revision().equals(Long.toString(prefs.getLong("revision:" + room, 0))))
                && legacyImage().getBaseFile().isFile()) return legacyImage();
        return page.revision().equals("0") ? null : pageImage(page);
    }

    Bitmap cachedImage(Page page) throws IOException {
        AtomicFile image = cachedBackground(page);
        return image == null ? null : read(image);
    }

    Bitmap loadImage(Page page) throws IOException {
        Bitmap cached = cachedImage(page);
        if (cached != null || !online || page.revision().equals("0")) return cached;
        HttpUrl url = canvas(page.id()).addPathSegment("background").addPathSegment(page.revision()).build();
        try (Response response = execute(request().url(url).build())) {
            byte[] png = response.body().bytes();
            Bitmap image = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (image == null) throw new IOException("底图无法解码");
            save(pageImage(page), new ByteArrayInputStream(png), MAX_PAGE_BYTES);
            return image;
        }
    }

    Bitmap thumbnail(Page page) throws IOException {
        AtomicFile cached = cachedBackground(page);
        if (cached == null) return null;
        File image = cached.getBaseFile();
        if (!image.isFile()) {
            Bitmap fetched = loadImage(page);
            if (fetched != null) fetched.recycle();
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(image.getPath(), options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 320) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeFile(image.getPath(), options);
    }

    Addition importFile(Uri uri) throws Exception {
        return importFile(uri, null);
    }

    Addition importFile(Uri uri, IntConsumer progress) throws Exception {
        File archive = File.createTempFile("board-pages-", ".zip", app.getCacheDir());
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(archive)))) {
                if (isPdf(uri)) writePdf(uri, zip);
                else writePage(zip, 1, image(uri));
                writeMarker(zip, "complete");
            }
            return addPages(archive, false, progress);
        } finally {
            archive.delete();
        }
    }

    Addition addBlankPage() throws Exception {
        File archive = File.createTempFile("board-pages-", ".zip", app.getCacheDir());
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
                writeMarker(zip, "blank");
                writeMarker(zip, "complete");
            }
            return addPages(archive, true, null);
        } finally {
            archive.delete();
        }
    }

    private boolean canReuseFirst() {
        List<Page> pages = cachedPages();
        if (pages.size() != 1 || !pages.get(0).revision().equals("0") || legacyImage().getBaseFile().exists()) return false;
        var dao = database().boardDao();
        return database().runInTransaction(() -> dao.strokeCount(room) == 0 && dao.tombstoneCount(room) == 0
                && dao.outboxCount(room) == 0);
    }

    private Addition addPages(File archive, boolean blank, IntConsumer progress) throws Exception {
        String batch = UUID.randomUUID().toString();
        if (online) {
            if (archive.length() > MAX_ARCHIVE_BYTES) throw new IOException("导入内容超过 64 MiB，请拆分文件");
            HttpUrl url = canvas(room).addPathSegment("pages").addPathSegment(batch)
                    .addQueryParameter("reuseFirst", Boolean.toString(!blank && canReuseFirst())).build();
            RequestBody body = RequestBody.create(ZIP, archive);
            Request request = request().url(url)
                    .post(progress == null ? body : trackUpload(body, progress)).build();
            // A whole document can take longer to store than a single background.
            OkHttpClient upload = app.httpClient().newBuilder().writeTimeout(45, TimeUnit.SECONDS)
                    .readTimeout(45, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false).build();
            Call call = upload.newCall(request);
            Response receipt;
            try {
                receipt = call.execute();
            } catch (IOException failure) {
                if (call.isCanceled() || Thread.currentThread().isInterrupted()
                        || !(failure instanceof java.net.SocketTimeoutException
                        || failure instanceof java.net.SocketException
                        || failure instanceof EOFException)) throw failure;
                // Resend only transport failures, with the same server-side batch ID.
                receipt = upload.newCall(request).execute();
            }
            try (Response response = receipt) {
                requireSuccess(response);
                JSONObject result = new JSONObject(response.body().string());
                List<Page> pages = parsePages(result.getJSONArray("pages"));
                String firstPageId = result.getString("firstPageId");
                if (!blank) cacheImportedPages(archive, pages, firstPageId);
                storePages(pages);
                return new Addition(firstPageId, pages);
            }
        }
        synchronized (prefs) {
            return addLocalPages(archive, batch, !blank && canReuseFirst(), blank);
        }
    }

    private static RequestBody trackUpload(RequestBody body, IntConsumer progress) {
        return new RequestBody() {
            @Override public MediaType contentType() { return body.contentType(); }
            @Override public long contentLength() throws IOException { return body.contentLength(); }

            @Override public void writeTo(BufferedSink sink) throws IOException {
                long total = contentLength();
                progress.accept(0);
                BufferedSink tracked = Okio.buffer(new ForwardingSink(sink) {
                    private long sent;
                    private int percent;

                    @Override public void write(Buffer source, long byteCount) throws IOException {
                        super.write(source, byteCount);
                        sent += byteCount;
                        int next = (int) (sent * 100 / Math.max(1, total));
                        if (next != percent) {
                            percent = next;
                            progress.accept(percent);
                        }
                    }
                });
                body.writeTo(tracked);
                tracked.flush();
            }
        };
    }

    private void cacheImportedPages(File archive, List<Page> pages, String firstPageId) {
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            int index = 0;
            while (index < pages.size() && !pages.get(index).id().equals(firstPageId)) index++;
            long remaining = MAX_ARCHIVE_BYTES;
            ZipEntry entry;
            while (index < pages.size() && (entry = zip.getNextEntry()) != null
                    && !entry.getName().equals("complete")) {
                remaining -= save(pageImage(pages.get(index++)), zip, Math.min(remaining, MAX_PAGE_BYTES));
            }
        } catch (IOException ex) {
            android.util.Log.w("BoardFiles", "Imported backgrounds can be recovered from the server", ex);
        }
    }

    private Addition addLocalPages(File archive, String batch, boolean reuseFirst, boolean blank) throws Exception {
        List<Page> pages = new ArrayList<>(cachedPages());
        List<Page> added = new ArrayList<>();
        try {
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
                long remaining = MAX_ARCHIVE_BYTES;
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null && !entry.getName().equals("complete")) {
                    boolean replaceRoot = reuseFirst && added.isEmpty();
                    String id = replaceRoot ? room : room + ":page:" + UUID.randomUUID();
                    Page page = new Page(id, blank ? "0" : batch);
                    added.add(page);
                    if (!blank) remaining -= save(pageImage(page), zip, Math.min(remaining, MAX_PAGE_BYTES));
                    if (replaceRoot) pages.set(0, page);
                    else pages.add(page);
                }
            }
            var database = database();
            database.runInTransaction(() -> {
                for (Page page : added) {
                    if (!page.id().equals(room)) {
                        database.boardDao().upsertRoom(new RoomEntity(page.id(), null, true, System.currentTimeMillis()));
                    }
                }
            });
            storePages(pages);
        } catch (Exception ex) {
            for (Page page : added) pageImage(page).delete();
            throw ex;
        }
        return new Addition(added.get(0).id(), pages);
    }

    private BoardDatabase database() {
        return online ? app.database() : app.previewRooms().localRooms().database();
    }

    private void storePages(List<Page> pages) throws JSONException, IOException {
        JSONArray json = new JSONArray();
        for (Page page : pages) {
            json.put(new JSONObject().put("id", page.id()).put("revision", page.revision()));
        }
        String value = json.toString();
        if (value.equals(prefs.getString(pagesKey(), null))) return;
        if (!prefs.edit().putString(pagesKey(), value).commit()) {
            throw new IOException("保存画布列表失败");
        }
        cleanupUnusedPages();
    }

    void cleanupUnusedPages() {
        Set<String> referenced = new HashSet<>();
        try {
            for (var entry : prefs.getAll().entrySet()) {
                if (entry.getKey().startsWith("pages:") && entry.getValue() instanceof String json) {
                    for (Page page : parsePages(new JSONArray(json))) {
                        referenced.add(pageImage(page).getBaseFile().getName());
                    }
                }
            }
        } catch (JSONException invalidManifest) {
            return;
        }
        long cutoff = System.currentTimeMillis() - ORPHAN_GRACE_MS;
        File[] candidates = app.getFilesDir().listFiles();
        if (candidates == null) return;
        for (File file : candidates) {
            String name = file.getName();
            if (name.startsWith("page-") && name.endsWith(".png") && file.lastModified() < cutoff
                    && !referenced.contains(name)) {
                new AtomicFile(file).delete();
            }
        }
    }

    private static List<Page> parsePages(JSONArray json) throws JSONException {
        List<Page> pages = new ArrayList<>(json.length());
        for (int i = 0; i < json.length(); i++) {
            JSONObject page = json.getJSONObject(i);
            pages.add(new Page(page.getString("id"), page.getString("revision")));
        }
        return pages;
    }

    private boolean isPdf(Uri uri) throws IOException {
        if ("application/pdf".equals(app.getContentResolver().getType(uri))) return true;
        try (InputStream in = open(uri)) {
            return in.read() == '%' && in.read() == 'P' && in.read() == 'D' && in.read() == 'F' && in.read() == '-';
        }
    }

    private void writePdf(Uri uri, ZipOutputStream zip) throws IOException {
        // Some document providers supply a stream instead of a seekable descriptor.
        File pdf = File.createTempFile("board-import-", ".pdf", app.getCacheDir());
        try {
            try (InputStream in = open(uri); OutputStream out = new BufferedOutputStream(new FileOutputStream(pdf))) {
                copy(in, out);
            }
            ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
            PdfRenderer opened;
            try {
                opened = new PdfRenderer(descriptor);
            } catch (IOException | RuntimeException ex) {
                descriptor.close();
                throw ex;
            }
            try (PdfRenderer renderer = opened) {
                if (renderer.getPageCount() == 0) throw new IOException("PDF 没有页面");
                for (int i = 0; i < renderer.getPageCount(); i++) {
                    try (PdfRenderer.Page page = renderer.openPage(i)) {
                        float scale = (float) SIDE / Math.max(page.getWidth(), page.getHeight());
                        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(page.getWidth() * scale)),
                                Math.max(1, Math.round(page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                        try {
                            bitmap.eraseColor(Color.WHITE);
                            Matrix fit = new Matrix();
                            fit.setScale(scale, scale);
                            page.render(bitmap, null, fit, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        } catch (RuntimeException ex) {
                            bitmap.recycle();
                            throw ex;
                        }
                        writePage(zip, i + 1, bitmap);
                    }
                }
            }
        } finally {
            pdf.delete();
        }
    }

    private static void writePage(ZipOutputStream zip, int index, Bitmap bitmap) throws IOException {
        try {
            zip.putNextEntry(new ZipEntry(index + ".png"));
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) throw new IOException("底图编码失败");
            zip.closeEntry();
        } finally {
            bitmap.recycle();
        }
    }

    private static void writeMarker(ZipOutputStream zip, String marker) throws IOException {
        zip.putNextEntry(new ZipEntry(marker));
        zip.closeEntry();
    }

    private Bitmap image(Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = open(uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        int side = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (side / options.inSampleSize > SIDE * 2) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        try (InputStream in = open(uri)) {
            Bitmap decoded = BitmapFactory.decodeStream(in, null, options);
            if (decoded == null) throw new IOException("无法读取图片");
            float scale = Math.min(1f, (float) SIDE / Math.max(decoded.getWidth(), decoded.getHeight()));
            Bitmap scaled = Bitmap.createScaledBitmap(decoded, Math.max(1, Math.round(decoded.getWidth() * scale)),
                    Math.max(1, Math.round(decoded.getHeight() * scale)), true);
            if (scaled != decoded) decoded.recycle();
            return scaled;
        }
    }

    private InputStream open(Uri uri) throws IOException {
        InputStream input = app.getContentResolver().openInputStream(uri);
        if (input == null) throw new IOException("无法打开文件");
        return input;
    }

    private HttpUrl.Builder canvas(String id) {
        return HttpUrl.get(app.serverBaseUrl()).newBuilder().addPathSegments("api/rooms")
                .addPathSegment(id).addPathSegment("canvas");
    }

    private Request.Builder request() {
        return RoomAccess.scope(new Request.Builder(), room);
    }

    private Response execute(Request request) throws IOException {
        Response response = app.httpClient().newCall(request).execute();
        requireSuccess(response);
        return response;
    }

    private static void requireSuccess(Response response) throws IOException {
        if (!response.isSuccessful()) {
            response.close();
            if (response.code() == 413) throw new IOException("文件超过服务器上传上限，请分批导入");
            if (response.code() == 404) throw new IOException("找不到共享房间或接口，请确认服务器已更新");
            throw new IOException("服务器返回 " + response.code());
        }
    }

    private AtomicFile legacyImage() {
        return new AtomicFile(new File(app.getFilesDir(), "background-" + Uri.encode(room) + ".png"));
    }

    private AtomicFile pageImage(Page page) {
        return new AtomicFile(new File(app.getFilesDir(), "page-" + Uri.encode(page.id())
                + "-" + Uri.encode(page.revision()) + ".png"));
    }

    private static Bitmap read(AtomicFile file) throws IOException {
        try (InputStream input = file.openRead()) {
            return BitmapFactory.decodeStream(input);
        } catch (FileNotFoundException missing) {
            return null;
        }
    }

    private static long save(AtomicFile file, InputStream input, long limit) throws IOException {
        FileOutputStream out = file.startWrite();
        try {
            long bytes = 0;
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                bytes += count;
                if (bytes > limit) throw new IOException("页面解压内容超过大小上限");
                out.write(buffer, 0, count);
            }
            file.finishWrite(out);
            return bytes;
        } catch (IOException ex) {
            file.failWrite(out);
            throw ex;
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[16384];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
    }
}
