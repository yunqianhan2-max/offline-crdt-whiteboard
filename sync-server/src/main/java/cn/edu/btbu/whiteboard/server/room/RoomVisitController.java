package cn.edu.btbu.whiteboard.server.room;

import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("!dev-echo")
@RequestMapping("/api/rooms/{room}/visits")
public class RoomVisitController {
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    public RoomVisitController(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    public record Member(String nickname, int avatar) {}
    public record Visit(long seq, String nickname, int avatar) {}

    @PutMapping("/{id}")
    @Transactional
    public long arrive(@PathVariable("room") long room, @PathVariable("id") UUID id,
                       @RequestBody Member member) {
        if (member.nickname() == null || member.nickname().isBlank() || member.nickname().length() > 24
                || member.nickname().chars().anyMatch(Character::isISOControl)
                || member.avatar() < 0 || member.avatar() >= 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        // Order commits within each room so a polling client cannot skip a concurrent arrival.
        if (jdbc.queryForList("SELECT room_id FROM room WHERE room_id=? AND canvas_parent_id IS NULL FOR UPDATE",
                Long.class, room).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("""
                INSERT INTO room_visit (room_id,visit_id,nickname,avatar) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE visit_id=visit_id
                """, room, id.toString(), member.nickname().trim(), member.avatar());
        events.publishEvent(new RoomChange(room, RoomChange.Kind.VISITS_CHANGED));
        return jdbc.queryForObject("SELECT seq FROM room_visit WHERE room_id=? AND visit_id=?",
                Long.class, room, id.toString());
    }

    @GetMapping
    public List<Visit> arrivals(@PathVariable("room") long room, @RequestParam("after") long after) {
        return jdbc.query("SELECT seq,nickname,avatar FROM room_visit WHERE room_id=? AND seq>? ORDER BY seq LIMIT 64",
                (row, i) -> new Visit(row.getLong(1), row.getString(2), row.getInt(3)), room, after);
    }
}
