package cn.edu.btbu.whiteboard.server.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkPoint;
import cn.edu.btbu.whiteboard.core.InkStroke;
import cn.edu.btbu.whiteboard.core.MergeEngine;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Profile("!dev-echo")
public class BoardStore {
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
        if (counter.isEmpty()) {
            return Optional.empty();
        }

        List<InkStroke> strokes = jdbc.query("""
                SELECT stroke_id, device_id, order_counter, color_argb, width, points
                FROM stroke
                WHERE room_id = ?
                """, (row, rowNumber) -> new InkStroke(
                row.getString("stroke_id"),
                row.getString("device_id"),
                row.getLong("order_counter"),
                row.getInt("color_argb"),
                row.getFloat("width"),
                decodePoints(row.getString("points"))), roomId);
        List<String> tombstones = jdbc.queryForList(
                "SELECT stroke_id FROM stroke_tombstone WHERE room_id = ?", String.class, roomId);
        return Optional.of(MergeEngine.fromSnapshot(Long.toString(roomId), strokes, tombstones, counter.get()));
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
