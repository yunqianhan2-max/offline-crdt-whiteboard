package cn.edu.btbu.whiteboard.server.room;

import java.util.Map;
import java.util.Optional;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!dev-echo")
public class RoomStore {
    private final JdbcTemplate jdbc;
    private final SimpleJdbcInsert insertRoom;

    public RoomStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.insertRoom = new SimpleJdbcInsert(jdbc)
                .withTableName("room")
                .usingColumns("room_code")
                .usingGeneratedKeyColumns("room_id")
                .withoutTableColumnMetaDataAccess();
    }

    public Room create(String roomCode) {
        long roomId = insertRoom.executeAndReturnKey(Map.of("room_code", roomCode)).longValue();
        return new Room(roomId, roomCode, 0);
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
