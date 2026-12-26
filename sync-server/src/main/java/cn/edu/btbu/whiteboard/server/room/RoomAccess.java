package cn.edu.btbu.whiteboard.server.room;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Checks credentials before a room controller can access room or page data. */
@Configuration(proxyBeanMethods = false)
@Profile("!dev-echo")
public class RoomAccess implements WebMvcConfigurer, HandlerInterceptor {
    public static final String TOKEN_HEADER = "X-Whiteboard-Token";
    public static final String ROOM_HEADER = "X-Whiteboard-Room";
    private final RoomStore rooms;

    public RoomAccess(RoomStore rooms) {
        this.rooms = rooms;
    }

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/rooms/*/**")
                .excludePathPatterns("/api/rooms/by-code/**");
    }

    @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables)) {
            return true;
        }
        Object id = variables.containsKey("roomId") ? variables.get("roomId") : variables.get("room");
        if (id == null) return true;
        String token = request.getHeader(TOKEN_HEADER);
        if (token == null || token.length() != 43) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
        Long target = parseRoom(id.toString());
        Long root = target == null ? null : rooms.rootOf(target);
        if (root != null && permits(root, token)) return true;
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        return false;
    }

    public boolean permits(long root, String provided) {
        if (provided == null || provided.length() != 43) return false;
        String expected = rooms.accessToken(root);
        return expected != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    public static Long parseRoom(String value) {
        if (value == null) return null;
        try {
            long room = Long.parseLong(value);
            return room > 0 && Long.toString(room).equals(value) ? room : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
