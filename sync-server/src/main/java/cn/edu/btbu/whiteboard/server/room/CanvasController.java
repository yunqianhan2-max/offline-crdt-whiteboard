package cn.edu.btbu.whiteboard.server.room;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.context.annotation.Profile;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("!dev-echo")
@RequestMapping("/api/rooms/{roomId}/canvas")
public class CanvasController {
    private static final long MAX_IMPORT_BYTES = 64L * 1024 * 1024;
    private static final int MAX_IMPORT_PAGES = 256;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    private final cn.edu.btbu.whiteboard.server.store.BoardStore boards;

    public CanvasController(JdbcTemplate jdbc, cn.edu.btbu.whiteboard.server.store.BoardStore boards, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
        this.boards = boards;
    }

    @GetMapping(value="/snapshot", produces="application/json")
    public String snapshot(@PathVariable("roomId") long roomId) {
        return boards.loadSnapshot(roomId).map(cn.edu.btbu.whiteboard.core.SyncMessageCodec::encodeSnapshot)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record Metadata(String name, long createdAt, long revision) {}
    public record Page(String id, long revision) {}
    public record Pages(String firstPageId, List<Page> pages) {}
    public record Rename(String name) {}

    @GetMapping
    public Metadata metadata(@PathVariable("roomId") long roomId) {
        return jdbc.query("SELECT canvas_name, created_at, background_revision FROM room WHERE room_id=?",
                (row, index) -> new Metadata(row.getString(1), row.getTimestamp(2).getTime(),
                        row.getLong(3)), roomId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/pages")
    public List<Page> pages(@PathVariable("roomId") long roomId) {
        List<Page> pages = jdbc.query("""
                SELECT room_id, background_revision FROM room
                WHERE room_id=? OR canvas_parent_id=? ORDER BY canvas_position
                """, (row, index) -> new Page(Long.toString(row.getLong(1)), row.getLong(2)), roomId, roomId);
        if (pages.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return pages;
    }

    @PostMapping(value = "/pages/{batchId}", consumes = "application/zip")
    @Transactional(rollbackFor = IOException.class)
    public Pages addPages(@PathVariable("roomId") long roomId, @PathVariable("batchId") UUID batchId,
                          @RequestParam("reuseFirst") boolean reuseFirst, InputStream body) throws IOException {
        record Root(long revision, long counter) {}
        Root root = jdbc.query("""
                SELECT background_revision, max_seen_counter FROM room
                WHERE room_id=? AND canvas_parent_id IS NULL FOR UPDATE
                """, (row, index) -> new Root(row.getLong(1), row.getLong(2)), roomId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String batch = batchId.toString();
        List<Long> existing = jdbc.queryForList("SELECT first_page_id FROM canvas_page_batch WHERE room_id=? AND batch_id=?",
                Long.class, roomId, batch);
        if (!existing.isEmpty()) return new Pages(Long.toString(existing.get(0)), pages(roomId));

        long position = jdbc.queryForObject("SELECT COALESCE(MAX(canvas_position), 0) FROM room WHERE canvas_parent_id=?",
                Long.class, roomId);
        boolean useRoot = reuseFirst && position == 0 && root.revision() == 0 && root.counter() == 0;
        long firstId = 0;
        int entryCount = 0;
        long expanded = 0;
        boolean blank = false;
        boolean complete = false;
        try (ZipInputStream archive = new ZipInputStream(body)) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                String name = entry.getName();
                if (name.equals("complete") && firstId != 0 && archive.read() == -1 && archive.getNextEntry() == null) {
                    complete = true;
                    break;
                }
                byte[] png;
                if (name.equals("blank") && entryCount == 0 && archive.read() == -1) {
                    png = null;
                    blank = true;
                } else if (!blank && name.equals((entryCount + 1) + ".png")) {
                    png = readPng(archive);
                } else {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
                if (png != null) expanded += png.length;
                if (expanded > MAX_IMPORT_BYTES || entryCount == MAX_IMPORT_PAGES) {
                    throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
                }
                long pageId;
                if (useRoot && firstId == 0 && png != null) {
                    pageId = roomId;
                    saveBackground(pageId, png);
                } else {
                    pageId = RoomStore.nextRoomId();
                    jdbc.update("""
                            INSERT INTO room (room_id, canvas_parent_id, canvas_position, background_revision, background_png)
                            VALUES (?, ?, ?, ?, ?)
                            """, pageId, roomId, ++position, png == null ? 0 : 1, png);
                }
                entryCount++;
                if (firstId == 0) firstId = pageId;
            }
        }
        if (!complete) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        jdbc.update("INSERT INTO canvas_page_batch (room_id, batch_id, first_page_id) VALUES (?, ?, ?)", roomId, batch, firstId);
        events.publishEvent(new RoomChange(roomId, RoomChange.Kind.PAGES_CHANGED));
        return new Pages(Long.toString(firstId), pages(roomId));
    }

    @PutMapping("/name")
    public void rename(@PathVariable("roomId") long roomId, @RequestBody Rename rename) {
        if (rename.name() == null || rename.name().isBlank() || rename.name().length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        requireRoom(jdbc.update("UPDATE room SET canvas_name=? WHERE room_id=?", rename.name().trim(), roomId));
        events.publishEvent(new RoomChange(roomId, RoomChange.Kind.ROOM_META_CHANGED));
    }

    @GetMapping(value="/background/{revision}", produces="image/png")
    public ResponseEntity<byte[]> background(@PathVariable("roomId") long roomId,
                                              @PathVariable("revision") long revision) {
        return jdbc.query("SELECT background_png FROM room WHERE room_id=? AND background_revision=? AND background_png IS NOT NULL",
                (row, index) -> row.getBytes(1), roomId, revision).stream().findFirst()
                .map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PutMapping(value="/background", consumes="image/png")
    public void replaceBackground(@PathVariable("roomId") long roomId, InputStream body) throws IOException {
        saveBackground(roomId, readPng(body));
        events.publishEvent(new RoomChange(roomId, RoomChange.Kind.PAGES_CHANGED));
    }

    private static byte[] readPng(InputStream body) throws IOException {
        int limit = 5 * 1024 * 1024;
        byte[] png = body.readNBytes(limit + 1);
        if (png.length > limit) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        if (png.length < 33) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        ByteBuffer header = ByteBuffer.wrap(png);
        if (header.getLong() != 0x89504e470d0a1a0aL || header.getInt() != 13 || header.getInt() != 0x49484452
                || !validSide(header.getInt()) || !validSide(header.getInt())
                || javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png)) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return png;
    }

    private void saveBackground(long roomId, byte[] png) {
        requireRoom(jdbc.update("UPDATE room SET background_png=?, background_revision=background_revision+1 WHERE room_id=?", png, roomId));
    }

    private static boolean validSide(int side) { return side > 0 && side <= 1000; }

    private static void requireRoom(int count) {
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
