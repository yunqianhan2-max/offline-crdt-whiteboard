package cn.edu.btbu.whiteboard.server.socket;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import cn.edu.btbu.whiteboard.core.RoomPresence;
import cn.edu.btbu.whiteboard.server.room.RoomStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
@Profile("!dev-echo")
final class PresenceSocketHandler extends TextWebSocketHandler {
    private static final int CAPACITY = 48;
    private static final long LEASE = TimeUnit.SECONDS.toNanos(15);
    private final RoomStore rooms;
    private final Map<Long, Map<String, Peer>> groups = new ConcurrentHashMap<>();

    PresenceSocketHandler(RoomStore rooms) { this.rooms = rooms; }

    @Override public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        session.setTextMessageSizeLimit(RoomPresence.FRAME_LIMIT);
        try {
            String query = session.getUri() == null ? "" : session.getUri().getQuery();
            if (query == null || !query.startsWith("room=")) throw new IllegalArgumentException();
            long room = RoomPresence.roomNumber(query.substring(5));
            if (!rooms.isRootRoom(room)) throw new IllegalArgumentException();
            session.getAttributes().put("presenceRoom", room);
        } catch (IllegalArgumentException invalid) {
            session.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override protected void handleTextMessage(WebSocketSession session, TextMessage text) throws IOException {
        Object value = session.getAttributes().get("presenceRoom");
        if (!(value instanceof Long room) || !session.isOpen()) return;
        RoomPresence event;
        try { event = RoomPresence.decode(text.getPayload()); }
        catch (IllegalArgumentException invalid) { session.close(CloseStatus.BAD_DATA); return; }

        // Serialize membership changes and sends for this room, independent of durable board traffic.
        boolean[] accepted = {true};
        groups.compute(room, (key, existing) -> {
            Map<String, Peer> group = existing == null ? new java.util.LinkedHashMap<>() : existing;
            long now = System.nanoTime();
            var iterator = group.values().iterator();
            while (iterator.hasNext()) {
                Peer peer = iterator.next();
                if (!peer.session.isOpen() || now - peer.updated > LEASE) {
                    iterator.remove();
                    broadcast(group, peer.session, "leave:" + peer.event.id);
                }
            }
            Peer sender = group.get(session.getId());
            if (sender == null && (group.size() >= CAPACITY
                    || group.values().stream().anyMatch(peer -> peer.event.id.equals(event.id)))
                    || sender != null && !sender.event.id.equals(event.id)) {
                accepted[0] = false;
                return group.isEmpty() ? null : group;
            }
            if (sender != null && now - sender.updated < TimeUnit.MILLISECONDS.toNanos(24)) return group;
            if (sender == null) for (Peer peer : group.values()) send(session, peer.event.encode());
            group.put(session.getId(), new Peer(session, event, now));
            broadcast(group, session, event.encode());
            return group;
        });
        if (!accepted[0]) session.close(CloseStatus.POLICY_VIOLATION);
    }

    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object value = session.getAttributes().get("presenceRoom");
        if (value instanceof Long room) {
            groups.computeIfPresent(room, (key, group) -> {
                Peer removed = group.remove(session.getId());
                if (removed != null) broadcast(group, session, "leave:" + removed.event.id);
                return group.isEmpty() ? null : group;
            });
        }
    }

    private static void broadcast(Map<String, Peer> group, WebSocketSession except, String message) {
        for (Peer peer : group.values()) if (peer.session != except) send(peer.session, message);
    }

    private static void send(WebSocketSession session, String message) {
        try {
            if (session.isOpen()) session.sendMessage(new TextMessage(message));
        } catch (IOException | IllegalStateException ignored) {
            // The transport will remove the session on close or lease expiry.
        }
    }

    private record Peer(WebSocketSession session, RoomPresence event, long updated) {}
}
