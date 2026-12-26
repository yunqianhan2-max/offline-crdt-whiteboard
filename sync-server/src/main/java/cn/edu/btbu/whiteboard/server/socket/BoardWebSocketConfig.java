package cn.edu.btbu.whiteboard.server.socket;

import java.util.Map;

import cn.edu.btbu.whiteboard.server.room.RoomAccess;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
@Profile("!dev-echo")
public class BoardWebSocketConfig implements WebSocketConfigurer {
    private final BoardSocketHandler handler;
    private final PresenceSocketHandler presence;

    private final RoomAccess access;

    BoardWebSocketConfig(BoardSocketHandler handler, PresenceSocketHandler presence, RoomAccess access) {
        this.handler = handler;
        this.presence = presence;
        this.access = access;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        HandshakeInterceptor authenticate = new HandshakeInterceptor() {
            @Override public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler socket, Map<String, Object> attributes) {
                String token = request.getHeaders().getFirst(RoomAccess.TOKEN_HEADER);
                Long root = RoomAccess.parseRoom(request.getHeaders().getFirst(RoomAccess.ROOM_HEADER));
                if (root == null || !access.permits(root, token)) {
                    response.setStatusCode(token == null ? HttpStatus.UNAUTHORIZED : HttpStatus.FORBIDDEN);
                    return false;
                }
                attributes.put("authorizedRoom", root);
                return true;
            }

            @Override public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler socket, Exception failure) {}
        };
        registry.addHandler(handler, "/ws/board").addInterceptors(authenticate);
        registry.addHandler(presence, "/ws/presence").addInterceptors(authenticate);
    }
}
