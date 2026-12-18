package cn.edu.btbu.whiteboard.server.room;

import java.security.SecureRandom;
import java.util.Optional;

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
        jdbc.update("INSERT INTO room (room_id, room_code) VALUES (?, ?)", roomId, roomCode);
        return new Room(roomId, roomCode, 0);
    }

    static long nextRoomId() {
        return IDS.nextLong(1L << 52, 1L << 53);
    }

    public boolean isRootRoom(long room) {
        return !jdbc.queryForList("SELECT room_id FROM room WHERE room_id=? AND canvas_parent_id IS NULL",
                Long.class, room).isEmpty();
    }

    public Optional<Room> findByCode(String roomCode) {
        return jdbc.query("""
                SELECT room_id, room_code, max_seen_counter
                FROM room
                WHERE room_code = ?
                """, (row, rowNumber) -> new Room(
                row.getLong("room_id"),
                row.getString("room_code"),
                row.getLong("max_seen_counter")), roomCode).stream().findFirst();
    }

    public record Room(long roomId, String roomCode, long maxSeenCounter) {
    }
}
