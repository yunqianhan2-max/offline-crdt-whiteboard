package cn.edu.btbu.whiteboard.server.room;

import java.net.URI;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rooms")
@Profile("!dev-echo")
public class RoomController {
    private final RoomService rooms;

    public RoomController(RoomService rooms) {
        this.rooms = rooms;
    }

    @PostMapping
    public ResponseEntity<RoomResponse> createRoom() {
        RoomResponse response = RoomResponse.from(rooms.createRoom());
        return ResponseEntity.created(URI.create("/api/rooms/by-code/" + response.roomCode()))
                .header("Cache-Control", "no-store").body(response);
    }

    @GetMapping("/by-code/{code}")
    public ResponseEntity<?> findByCode(@PathVariable("code") String code) {
        return rooms.findByCode(code)
                .<ResponseEntity<?>>map(room -> ResponseEntity.ok().header("Cache-Control", "no-store").body(RoomResponse.from(room)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(new ErrorResponse("ROOM_NOT_FOUND", "Room code does not exist")));
    }

    @ExceptionHandler(RoomService.InvalidRoomCodeException.class)
    public ResponseEntity<ErrorResponse> invalidRoomCode() {
        return ResponseEntity.badRequest()
                .body(new ErrorResponse("INVALID_ROOM_CODE", "Expected a six-character room code"));
    }

    @ExceptionHandler(RoomService.RoomCodeUnavailableException.class)
    public ResponseEntity<ErrorResponse> roomCodeUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("ROOM_CODE_UNAVAILABLE", "Could not allocate a room code; retry later"));
    }

    public record RoomResponse(String roomId, String roomCode, String roomToken) {
        private static RoomResponse from(RoomStore.Room room) {
            return new RoomResponse(Long.toString(room.roomId()), room.roomCode(), room.accessToken());
        }
    }

    public record ErrorResponse(String code, String message) {
    }
}
