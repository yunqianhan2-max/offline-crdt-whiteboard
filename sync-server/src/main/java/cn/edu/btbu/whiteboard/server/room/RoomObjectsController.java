package cn.edu.btbu.whiteboard.server.room;

import java.util.ArrayList;
import java.util.List;

import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;
import org.springframework.context.annotation.Profile;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("!dev-echo")
@RequestMapping("/api/rooms/{room}/objects")
public class RoomObjectsController {
    private static final int UPLOAD_LIMIT = 16, DOWNLOAD_LIMIT = 32;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    public RoomObjectsController(JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    public record Operation(String deviceId, long counter, String payload) {}
    public record Push(long cursor, List<Operation> operations) {}
    public record Exchange(long cursor, boolean more, List<Operation> operations) {}
    private record Stored(long seq, Operation operation) {}

    @PostMapping("/exchange")
    @Transactional
    public Exchange exchange(@PathVariable("room") long room, @RequestBody Push push) {
        if (push == null || push.cursor() < 0 || push.operations() == null
                || push.operations().size() > UPLOAD_LIMIT) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        List<ObjectDelta> deltas = new ArrayList<>();
        try {
            for (Operation op : push.operations()) {
                if (op == null || op.counter() >= Long.MAX_VALUE - 1_000_000) throw new IllegalArgumentException();
                deltas.add(ObjectWireCodec.decode(Long.toString(room), op.counter(), op.deviceId(), op.payload()));
            }
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid object operation");
        }

        // Commit order and cursor order must agree within a page. The v1 room record is the lock.
        String roomLookup = "SELECT room_id FROM room WHERE room_id=?" + (deltas.isEmpty() ? "" : " FOR UPDATE");
        if (jdbc.queryForList(roomLookup, Long.class, room).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        boolean changed = false;
        for (ObjectDelta delta : deltas) changed |= accept(room, delta);
        if (changed) events.publishEvent(new RoomChange(room, RoomChange.Kind.OBJECTS_CHANGED));
        List<Stored> stored = jdbc.query("""
                SELECT seq, device_id, counter, payload FROM accepted_object_update
                WHERE room_id=? AND seq>? ORDER BY seq LIMIT ?
                """, (row, index) -> new Stored(row.getLong(1),
                new Operation(row.getString(2), row.getLong(3), row.getString(4))),
                room, push.cursor(), DOWNLOAD_LIMIT + 1);
        boolean more = stored.size() > DOWNLOAD_LIMIT;
        List<Operation> outgoing = new ArrayList<>();
        long cursor = push.cursor();
        for (int i = 0; i < Math.min(DOWNLOAD_LIMIT, stored.size()); i++) {
            Stored operation = stored.get(i);
            cursor = operation.seq();
            outgoing.add(operation.operation());
        }
        return new Exchange(cursor, more, outgoing);
    }

    private boolean accept(long room, ObjectDelta delta) {
        String device = delta.getVersion().getDeviceId();
        long counter = delta.getVersion().getCounter();
        String payload = ObjectWireCodec.encode(delta);
        List<String> existing = jdbc.queryForList("""
                SELECT payload FROM accepted_object_update WHERE room_id=? AND device_id=? AND counter=?
                """, String.class, room, device, counter);
        if (!existing.isEmpty()) {
            if (!existing.get(0).equals(payload)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Operation differs");
            return false;
        }
        boolean create = delta.getKind() == ObjectDelta.Kind.CREATE_OBJECT;
        if (create && !jdbc.queryForList("""
                SELECT seq FROM accepted_object_update WHERE room_id=? AND object_id=? AND is_create=TRUE
                """, Long.class, room, delta.getObjectId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Object already created");
        }
        jdbc.update("""
                INSERT INTO accepted_object_update (room_id,device_id,counter,object_id,is_create,payload)
                VALUES (?,?,?,?,?,?)
                """, room, device, counter, delta.getObjectId(), create, payload);
        return true;
    }
}
