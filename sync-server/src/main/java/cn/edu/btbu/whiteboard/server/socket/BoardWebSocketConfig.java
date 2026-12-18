package cn.edu.btbu.whiteboard.server.socket;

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

    BoardWebSocketConfig(BoardSocketHandler handler, PresenceSocketHandler presence) {
        this.handler = handler;
        this.presence = presence;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/board");
        registry.addHandler(presence, "/ws/presence");
    }
}
