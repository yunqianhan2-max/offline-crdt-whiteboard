package cn.edu.btbu.whiteboard.server.socket;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import cn.edu.btbu.whiteboard.core.BoardState;
import cn.edu.btbu.whiteboard.core.InkDelta;
import cn.edu.btbu.whiteboard.server.store.BoardStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
@Profile("!dev-echo")
class BoardSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(BoardSocketHandler.class);
    // Match the current Android UPDATE allowance, which is larger than the container default.
    private static final int TEXT_MESSAGE_BUFFER = 64 * 1024;

    private final BoardProtocol protocol;
    private final RoomTaskQueue rooms;
    private final BoardStore boards;
    private final ConcurrentMap<String, Client> clients = new ConcurrentHashMap<>();

    BoardSocketHandler(BoardProtocol protocol, RoomTaskQueue rooms, BoardStore boards) {
        this.protocol = protocol;
        this.rooms = rooms;
        this.boards = boards;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(TEXT_MESSAGE_BUFFER);
        clients.put(session.getId(), new Client(session));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage text) {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        BoardProtocol.ClientMessage message;
        try {
            message = protocol.read(text.getPayload());
        } catch (IllegalArgumentException invalid) {
            reject(session, invalid);
            return;
        }

        try {
            // Retain the order of messages from this connection even if it joins another room.
            rooms.submit(message.roomId(), () -> {
                if (message instanceof BoardProtocol.Join join) {
                    join(client, join);
                } else if (message instanceof BoardProtocol.Update update) {
                    update(client, update);
                }
                return null;
            }).join();
        } catch (CompletionException failed) {
            if (failed.getCause() instanceof IllegalArgumentException invalid) {
                reject(session, invalid);
            } else {
                log.warn("Board operation failed in room {}", message.roomId(), failed.getCause());
                disconnect(session, CloseStatus.SERVER_ERROR);
            }
        }
    }

    private void join(Client client, BoardProtocol.Join join) {
        BoardState board = boards.loadSnapshot(join.roomId())
                .orElseThrow(() -> new IllegalArgumentException("Unknown room"));
        try {
            client.bindAfterSnapshot(join, new TextMessage(protocol.snapshot(board)));
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    private void update(Client sender, BoardProtocol.Update message) {
        InkDelta delta = message.delta();
        long roomId = message.roomId();
        if (!sender.matches(roomId, delta.getDeviceId())) {
            throw new IllegalArgumentException("UPDATE must match the joined room and device");
        }

        String normalizedUpdate = protocol.update(delta);
        TextMessage ack = new TextMessage(protocol.ack(delta));
        // The transactional store returns after commit. A failed write reaches neither send.
        BoardStore.SaveResult result = boards.saveUpdate(delta, BoardProtocol.payloadHash(normalizedUpdate));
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
        private BoardProtocol.Join membership;

        private Client(WebSocketSession session) {
            this.session = session;
        }

        // A switch and all sends share this lock, so no old-room UPDATE can follow the new SNAPSHOT.
        synchronized void bindAfterSnapshot(BoardProtocol.Join join, TextMessage snapshot) throws IOException {
            if (session.isOpen()) {
                session.sendMessage(snapshot);
                membership = join;
            }
        }

        synchronized boolean matches(long roomId, String deviceId) {
            return inRoom(roomId) && membership.deviceId().equals(deviceId);
        }

        synchronized void sendInRoom(long roomId, TextMessage message) throws IOException {
            if (inRoom(roomId) && session.isOpen()) {
                session.sendMessage(message);
            }
        }

        private boolean inRoom(long roomId) {
            return membership != null && membership.roomId() == roomId;
        }
    }
}
