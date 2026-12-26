package cn.edu.btbu.whiteboard.server.room;

import java.security.SecureRandom;
import java.util.Optional;
import java.util.Base64;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!dev-echo")
public class RoomStore {
    private static final SecureRandom IDS = new SecureRandom();
    private final JdbcTemplate jdbc;

    public RoomStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Room create(String roomCode) {
        // Phones keep room IDs across server rebuilds. Use a random, JSON-safe
        // integer above the legacy sequential IDs. RoomService retries key collisions.
        long roomId = nextRoomId();
        String token = newToken();
        jdbc.update("INSERT INTO room (room_id, room_code, access_token) VALUES (?, ?, ?)",
                roomId, roomCode, token);
        return new Room(roomId, roomCode, 0, token);
    }

    static long nextRoomId() {
        return IDS.nextLong(1L << 52, 1L << 53);
    }

    public Optional<Room> findByCode(String roomCode) {
        return jdbc.query("""
                SELECT room_id, room_code, max_seen_counter, access_token
                FROM room
                WHERE room_code = ?
                """, (row, rowNumber) -> new Room(
                row.getLong("room_id"),
                row.getString("room_code"),
                row.getLong("max_seen_counter"), row.getString("access_token")), roomCode)
                .stream().findFirst().map(this::ensureToken);
    }

    private Room ensureToken(Room room) {
        if (room.accessToken() != null) return room;
        jdbc.update("UPDATE room SET access_token = ? WHERE room_id = ? AND access_token IS NULL",
                newToken(), room.roomId());
        return new Room(room.roomId(), room.roomCode(), room.maxSeenCounter(), accessToken(room.roomId()));
    }

    public String accessToken(long room) {
        var matches = jdbc.queryForList(
                "SELECT access_token FROM room WHERE room_id = ? AND canvas_parent_id IS NULL", String.class, room);
        return matches.isEmpty() ? null : matches.get(0);
    }

    public Long rootOf(long room) {
        return jdbc.queryForList("SELECT COALESCE(canvas_parent_id, room_id) FROM room WHERE room_id = ?",
                Long.class, room).stream().findFirst().orElse(null);
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        IDS.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record Room(long roomId, String roomCode, long maxSeenCounter, String accessToken) {
    }
}
