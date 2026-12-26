package cn.edu.btbu.whiteboard.server.socket;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.core.SyncMessageCodec;
import cn.edu.btbu.whiteboard.server.store.BoardStore;
import cn.edu.btbu.whiteboard.server.room.RoomStore;
import cn.edu.btbu.whiteboard.server.room.RoomChange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
@Profile("!dev-echo")
class BoardSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(BoardSocketHandler.class);
    private final RoomTaskQueue rooms;
    private final BoardStore boards;
    private final ConcurrentMap<String, Client> clients = new ConcurrentHashMap<>();

    private final RoomStore roomStore;

    BoardSocketHandler(RoomTaskQueue rooms, BoardStore boards, RoomStore roomStore) {
        this.rooms = rooms;
        this.boards = boards;
        this.roomStore = roomStore;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(SyncMessageCodec.MAX_UPDATE_BYTES);
        clients.put(session.getId(), new Client(session));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage text) {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        SyncMessageCodec.Message message;
        long roomId;
        try {
            if (text.getPayloadLength() > SyncMessageCodec.MAX_UPDATE_BYTES) {
                throw new IllegalArgumentException("Client frame exceeds the v1 limit");
            }
            message = SyncMessageCodec.decode(text.getPayload());
            if (message.type != SyncMessageCodec.Type.JOIN && message.type != SyncMessageCodec.Type.UPDATE) {
                throw new IllegalArgumentException("Expected JOIN or UPDATE from a client");
            }
            roomId = Long.parseLong(message.roomId);
            if (roomId <= 0 || !Long.toString(roomId).equals(message.roomId)) {
                throw new IllegalArgumentException("Invalid roomId");
            }
        } catch (IllegalArgumentException invalid) {
            reject(session, invalid);
            return;
        }

        try {
            // Retain the order of messages from this connection even if it joins another room.
            rooms.submit(roomId, () -> {
                if (message.type == SyncMessageCodec.Type.JOIN) {
                    Long root = roomStore.rootOf(roomId);
                    if (root == null || !root.equals(session.getAttributes().get("authorizedRoom"))) {
                        throw new IllegalArgumentException("Room access denied");
                    }
                    join(client, roomId, message.deviceId);
                } else {
                    update(client, roomId, message.update);
                }
                return null;
            }).join();
        } catch (CompletionException failed) {
            if (failed.getCause() instanceof IllegalArgumentException invalid) {
                reject(session, invalid);
            } else {
                log.warn("Board operation failed in room {}", roomId, failed.getCause());
                disconnect(session, CloseStatus.SERVER_ERROR);
            }
        }
    }

    private void join(Client client, long roomId, String deviceId) {
        BoardState board = boards.loadSnapshot(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown room"));
        try {
            client.bindAfterSnapshot(roomId, deviceId, new TextMessage(SyncMessageCodec.encodeSnapshot(board)));
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    private void update(Client sender, long roomId, InkDelta delta) {
        if (!sender.matches(roomId, delta.getDeviceId())) {
            throw new IllegalArgumentException("UPDATE must match the joined room and device");
        }

        String normalizedUpdate = SyncMessageCodec.encodeUpdate(delta);
        TextMessage ack = new TextMessage(SyncMessageCodec.encodeAck(delta.getRoomId(), delta.getOpId()));
        // The transactional store returns after commit. A failed write reaches neither send.
        BoardStore.SaveResult result = boards.saveUpdate(delta, normalizedUpdate);
        send(sender, roomId, ack);
        if (result == BoardStore.SaveResult.SAVED) {
            TextMessage broadcast = new TextMessage(normalizedUpdate);
            for (Client peer : clients.values()) {
                if (peer != sender) {
                    send(peer, roomId, broadcast);
                }
            }
        }
    }

    private void send(Client client, long roomId, TextMessage message) {
        try {
            client.sendInRoom(roomId, message);
        } catch (IOException | IllegalStateException failed) {
            log.debug("Board connection {} could not receive a message", client.session.getId(), failed);
            disconnect(client.session, CloseStatus.SERVER_ERROR);
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void roomChanged(RoomChange change) {
        boolean pageOnly = change.kind() == RoomChange.Kind.OBJECTS_CHANGED;
        Long root = pageOnly ? null : roomStore.rootOf(change.room());
        TextMessage message = new TextMessage(
                "{\"version\":1,\"type\":\"%s\",\"roomId\":\"%d\"}"
                        .formatted(change.kind().name(), change.room()));
        for (Client client : clients.values()) {
            if (pageOnly) {
                send(client, change.room(), message);
            } else if (root != null && root.equals(client.session.getAttributes().get("authorizedRoom"))) {
                try {
                    client.sendRoomNotice(message);
                } catch (IOException | IllegalStateException failed) {
                    disconnect(client.session, CloseStatus.SERVER_ERROR);
                }
            }
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        log.debug("Board connection {} failed", session.getId(), error);
        disconnect(session, CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    private void reject(WebSocketSession session, IllegalArgumentException invalid) {
        log.debug("Invalid board message on connection {}: {}", session.getId(), invalid.getMessage());
        disconnect(session, CloseStatus.POLICY_VIOLATION);
    }

    private void disconnect(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (IOException failed) {
            log.debug("Could not close board connection {}", session.getId(), failed);
        }
    }

    private static final class Client {
        private final WebSocketSession session;
        private long joinedRoomId;
        private String joinedDeviceId;

        private Client(WebSocketSession session) {
            this.session = session;
        }

        // A switch and all sends share this lock, so no old-room UPDATE can follow the new SNAPSHOT.
        synchronized void bindAfterSnapshot(long roomId, String deviceId, TextMessage snapshot) throws IOException {
            if (session.isOpen()) {
                session.sendMessage(snapshot);
                joinedRoomId = roomId;
                joinedDeviceId = deviceId;
            }
        }

        synchronized boolean matches(long roomId, String deviceId) {
            return joinedRoomId == roomId && deviceId.equals(joinedDeviceId);
        }

        synchronized void sendRoomNotice(TextMessage message) throws IOException {
            if (joinedRoomId != 0 && session.isOpen()) session.sendMessage(message);
        }

        synchronized void sendInRoom(long roomId, TextMessage message) throws IOException {
            if (joinedRoomId == roomId && session.isOpen()) {
                session.sendMessage(message);
            }
        }

    }
}
