package cn.edu.btbu.whiteboard.server.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Repository
@Profile("!dev-echo")
public class BoardStore {
    public enum SaveResult { SAVED, ALREADY_SAVED }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public BoardStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** 在同一数据库快照内读取计数、笔迹和擦除标记。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Optional<BoardState> loadSnapshot(long roomId) {
        Optional<Long> counter = jdbc.queryForList(
                "SELECT max_seen_counter FROM room WHERE room_id = ?", Long.class, roomId)
                .stream().findFirst();
        return counter.map(value -> readState(roomId, value));
    }

    private BoardState readState(long roomId, long counter) {
        List<InkStroke> strokes = jdbc.query("""
                SELECT stroke_id, device_id, order_counter, color_argb, width, points
                FROM stroke
                WHERE room_id = ?
                """, this::readStroke, roomId);
        List<String> tombstones = jdbc.queryForList(
                "SELECT stroke_id FROM stroke_tombstone WHERE room_id = ?", String.class, roomId);
        return MergeEngine.fromSnapshot(Long.toString(roomId), strokes, tombstones, counter);
    }

    /** 提交后调用方才可以对本次操作发送 ACK。先锁房间行，避免并发检查产生重复写入。 */
    @Transactional
    public SaveResult saveUpdate(InkDelta update, String normalizedUpdate) {
        long roomId = Long.parseLong(update.getRoomId());
        List<Long> counters = jdbc.queryForList("SELECT max_seen_counter FROM room WHERE room_id = ? FOR UPDATE",
                Long.class, roomId);
        if (counters.isEmpty()) {
            throw new IllegalArgumentException("Unknown room");
        }

        byte[] payloadHash = sha256(normalizedUpdate.getBytes(StandardCharsets.UTF_8));
        List<byte[]> existing = jdbc.queryForList("""
                SELECT payload_hash FROM accepted_update WHERE room_id = ? AND op_id = ?
                """, byte[].class, roomId, update.getOpId());
        if (!existing.isEmpty()) {
            if (!Arrays.equals(existing.get(0), payloadHash)
                    && !matchesLegacyHash(existing.get(0), update, normalizedUpdate)) {
                throw new IllegalArgumentException("opId already identifies a different update");
            }
            return SaveResult.ALREADY_SAVED;
        }

        // Check the exact snapshot peers will need to join, before acknowledging a new operation.
        BoardState current = readState(roomId, counters.get(0));
        SyncMessageCodec.encodeSnapshot(MergeEngine.apply(current, update));
        if (update.getKind() == InkDelta.Kind.ADD) {
            if (!current.getStrokes().containsKey(update.getStroke().getStrokeId())) {
                insertStroke(roomId, update.getStroke());
            }
        } else {
            jdbc.batchUpdate("""
                    INSERT INTO stroke_tombstone (room_id, stroke_id) VALUES (?, ?)
                    ON DUPLICATE KEY UPDATE stroke_id = stroke_tombstone.stroke_id
                    """, update.getErasedStrokeIds().stream().map(id -> new Object[]{roomId, id}).toList());
        }
        jdbc.update("UPDATE room SET max_seen_counter = GREATEST(max_seen_counter, ?) WHERE room_id = ?",
                update.getCounter(), roomId);
        jdbc.update("INSERT INTO accepted_update (room_id, op_id, payload_hash) VALUES (?, ?, ?)",
                roomId, update.getOpId(), payloadHash);
        return SaveResult.SAVED;
    }

    private boolean matchesLegacyHash(byte[] stored, InkDelta update, String normalizedUpdate) {
        // The original v1 server used Jackson's float spelling when hashing an ADD.
        if (update.getKind() != InkDelta.Kind.ADD) {
            return false;
        }
        ObjectNode frame = (ObjectNode) json.readTree(normalizedUpdate);
        ObjectNode stroke = (ObjectNode) frame.path("delta").path("stroke");
        stroke.put("width", update.getStroke().getWidth());
        return Arrays.equals(stored, sha256(json.writeValueAsBytes(frame)));
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private void insertStroke(long roomId, InkStroke stroke) {
        String points = json.writeValueAsString(stroke.getPoints().stream()
                .map(point -> List.of(point.getX(), point.getY())).toList());
        jdbc.update("""
                INSERT INTO stroke (room_id, stroke_id, device_id, order_counter, color_argb, width, points)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, roomId, stroke.getStrokeId(), stroke.getDeviceId(), stroke.getOrderCounter(),
                stroke.getColorArgb(), stroke.getWidth(), points);
    }

    private InkStroke readStroke(ResultSet row, int rowNumber) throws SQLException {
        return new InkStroke(row.getString("stroke_id"), row.getString("device_id"),
                row.getLong("order_counter"), row.getInt("color_argb"), row.getFloat("width"),
                decodePoints(row.getString("points")));
    }

    private List<InkPoint> decodePoints(String encoded) {
        JsonNode points = json.readTree(encoded);
        if (!points.isArray()) {
            throw new IllegalStateException("Stored stroke points must be an array");
        }
        List<InkPoint> decoded = new ArrayList<>(points.size());
        for (JsonNode point : points) {
            if (!point.isArray() || point.size() != 2) {
                throw new IllegalStateException("A stored point must be a pair of coordinates");
            }
            decoded.add(new InkPoint(integer(point.get(0)), integer(point.get(1))));
        }
        return decoded;
    }

    private static int integer(JsonNode coordinate) {
        if (!coordinate.isIntegralNumber() || !coordinate.canConvertToInt()) {
            throw new IllegalStateException("A stored coordinate must be an integer");
        }
        return coordinate.intValue();
    }
}
