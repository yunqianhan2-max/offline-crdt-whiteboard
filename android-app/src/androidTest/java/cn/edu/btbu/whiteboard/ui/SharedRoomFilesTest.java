package cn.edu.btbu.whiteboard.ui;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import androidx.test.platform.app.InstrumentationRegistry;
import cn.edu.btbu.whiteboard.WhiteboardApp;
import java.io.File;
import java.io.FileOutputStream;
import java.util.UUID;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

public class SharedRoomFilesTest {
    @Test public void openBoardShowsAnotherMembersArrivalTitleAndPageCount() throws Exception {
        String base = InstrumentationRegistry.getArguments().getString("collabBaseUrl");
        assumeNotNull(base);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        WhiteboardApp app = WhiteboardApp.from(instrumentation.getTargetContext());
        String previous = app.serverBaseUrl();
        UserProfile original = UserProfile.read(app);
        try {
            app.setServerBaseUrl(base);
            new UserProfile("房主", 0).save(app);
            JSONObject created;
            try (Response response = app.httpClient().newCall(new Request.Builder().url(base + "/api/rooms")
                    .post(RequestBody.create(null, new byte[0])).build()).execute()) {
                assertEquals(201, response.code());
                created = new JSONObject(response.body().string());
            }
            String room = created.getString("roomId");
            app.rememberRoomCode(room, created.getString("roomCode"));
            BoardFiles peer = new BoardFiles(app, room, true);
            var intent = new android.content.Intent(app, LocalBoardActivity.class)
                    .putExtra(RoomActivity.EXTRA_ROOM_ID, room)
                    .putExtra(RoomActivity.EXTRA_ROOM_CODE, created.getString("roomCode"))
                    .putExtra(RoomActivity.EXTRA_ONLINE_ROOM, true);
            try (var scenario = androidx.test.core.app.ActivityScenario.<LocalBoardActivity>launch(intent)) {
                long deadline = android.os.SystemClock.elapsedRealtime() + 10000;
                while (peer.arrivals(0).length() == 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(100);
                }
                assertEquals(1, peer.arrivals(0).length());
                peer.rename("房间新名称");
                peer.addBlankPage();
                peer.registerVisit(UUID.randomUUID().toString(), new UserProfile("新成员", 2));
                java.util.concurrent.atomic.AtomicBoolean announced = new java.util.concurrent.atomic.AtomicBoolean();
                deadline = android.os.SystemClock.elapsedRealtime() + 12000;
                do {
                    scenario.onActivity(a -> {
                        android.widget.TextView banner = a.findViewById(cn.edu.btbu.whiteboard.R.id.arrival_banner);
                        announced.set(banner.isShown() && banner.getText().toString().contains("新成员 加入了房间"));
                    });
                    if (!announced.get()) Thread.sleep(75);
                } while (!announced.get() && android.os.SystemClock.elapsedRealtime() < deadline);
                assertTrue("The room should show the member arrival banner", announced.get());
                java.util.concurrent.atomic.AtomicBoolean updated = new java.util.concurrent.atomic.AtomicBoolean();
                deadline = android.os.SystemClock.elapsedRealtime() + 8000;
                do {
                    scenario.onActivity(a -> {
                        android.widget.TextView title = a.findViewById(cn.edu.btbu.whiteboard.R.id.board_title);
                        android.widget.TextView page = a.findViewById(cn.edu.btbu.whiteboard.R.id.page_number);
                        updated.set("房间新名称".contentEquals(title.getText()) && "1 / 2".contentEquals(page.getText()));
                    });
                    if (!updated.get()) Thread.sleep(100);
                } while (!updated.get() && android.os.SystemClock.elapsedRealtime() < deadline);
                assertTrue("Open board should refresh the title and pages", updated.get());
                deadline = android.os.SystemClock.elapsedRealtime() + 3500;
                do {
                    scenario.onActivity(a -> announced.set(a.findViewById(
                            cn.edu.btbu.whiteboard.R.id.arrival_banner).isShown()));
                    if (announced.get()) Thread.sleep(75);
                } while (announced.get() && android.os.SystemClock.elapsedRealtime() < deadline);
                assertFalse("The member arrival banner should dismiss automatically", announced.get());
            }
        } finally {
            original.save(app);
            if (previous.equals(WhiteboardApp.DEFAULT_SERVER_BASE_URL)) app.resetServerBaseUrl();
            else app.setServerBaseUrl(previous);
        }
    }

    @Test public void secondMemberSeesChangesAndAllPagesExportWithTheirBackgrounds() throws Exception {
        String base = InstrumentationRegistry.getArguments().getString("collabBaseUrl");
        assumeNotNull(base);
        WhiteboardApp app = WhiteboardApp.from(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String previous = app.serverBaseUrl();
        File png = File.createTempFile("import-", ".png", app.getCacheDir());
        File pdf = File.createTempFile("export-", ".pdf", app.getCacheDir());
        try {
            app.setServerBaseUrl(base);
            String room;
            try (Response response = app.httpClient().newCall(new Request.Builder().url(base + "/api/rooms")
                    .post(RequestBody.create(null, new byte[0])).build()).execute()) {
                assertEquals(201, response.code());
                JSONObject created = new JSONObject(response.body().string());
                room = created.getString("roomId");
                app.rememberRoomCode(room, created.getString("roomCode"));
            }
            BoardFiles host = new BoardFiles(app, room, true);
            BoardFiles guest = new BoardFiles(app, room, true);
            long baseline = host.registerVisit(UUID.randomUUID().toString(), new UserProfile("甲", 1));
            String visit = UUID.randomUUID().toString();
            long joined = guest.registerVisit(visit, new UserProfile("乙", 2));
            assertEquals(joined, guest.registerVisit(visit, new UserProfile("乙", 2)));
            var arrivals = host.arrivals(baseline);
            assertEquals(1, arrivals.length());
            assertEquals("乙", arrivals.getJSONObject(0).getString("nickname"));
            assertEquals(2, arrivals.getJSONObject(0).getInt("avatar"));
            assertEquals(0, guest.arrivals(joined).length());
            host.rename("讨论草图");
            host.addBlankPage();
            assertEquals(2, guest.refreshPages().size());
            assertEquals("讨论草图", guest.title());
            Bitmap source = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888);
            source.eraseColor(Color.RED);
            try (var out = new FileOutputStream(png)) { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, out)); }
            source.recycle();
            guest.importFile(Uri.fromFile(png));
            try (var out = new FileOutputStream(pdf)) { host.exportSharedPdf(out); }
            try (var fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
                 var reader = new PdfRenderer(fd)) {
                assertEquals(3, reader.getPageCount());
                try (var page = reader.openPage(2)) {
                    Bitmap sample = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888);
                    page.render(sample, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    assertEquals(Color.RED, sample.getPixel(40, 40));
                    sample.recycle();
                }
            }
        } finally {
            if (previous.equals(WhiteboardApp.DEFAULT_SERVER_BASE_URL)) app.resetServerBaseUrl();
            else app.setServerBaseUrl(previous);
            png.delete();
            pdf.delete();
        }
    }
}
