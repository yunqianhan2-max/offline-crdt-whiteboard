package cn.edu.btbu.whiteboard.sync;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Attaches a room credential to REST calls and WebSocket handshakes. */
public final class RoomAccess implements Interceptor {
    private record Scope(String root) {}
    private record Key(String origin, String root) {}

    private final OkHttpClient lookupClient;
    private final Map<Key, String> codes = new ConcurrentHashMap<>();
    private final Map<Key, String> tokens = new ConcurrentHashMap<>();

    public RoomAccess(OkHttpClient lookupClient) {
        this.lookupClient = lookupClient;
    }

    private static Key key(HttpUrl url, String root) {
        return new Key(url.resolve("/").toString(), root);
    }

    public void rememberCode(String origin, String root, String code) {
        if (RoomApi.isValidCode(code)) codes.put(key(HttpUrl.get(origin), root), code);
    }

    public void rememberRoom(String origin, RoomApi.RoomInfo room) {
        rememberCode(origin, room.roomId(), room.roomCode());
        if (room.roomToken() != null) tokens.put(key(HttpUrl.get(origin), room.roomId()), room.roomToken());
    }

    public static Request.Builder scope(Request.Builder builder, String root) {
        return builder.tag(Scope.class, new Scope(root));
    }

    @Override public Response intercept(Chain chain) throws IOException {
        Request original = chain.request();
        Scope scope = original.tag(Scope.class);
        if (scope == null) return chain.proceed(original);
        Key key = key(original.url(), scope.root());
        String token;
        try {
            token = tokens.computeIfAbsent(key, this::lookupToken);
        } catch (UncheckedIOException failed) {
            throw failed.getCause();
        }
        Response response = chain.proceed(original.newBuilder()
                .header("X-Whiteboard-Room", key.root()).header("X-Whiteboard-Token", token).build());
        if (response.code() == 401 || response.code() == 403) tokens.remove(key, token);
        return response;
    }

    private String lookupToken(Key key) {
        try {
            return fetchToken(key);
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    private String fetchToken(Key key) throws IOException {
        String code = codes.get(key);
        if (code == null) throw new IOException("房间凭证缺失，请使用房间码重新加入");
        HttpUrl url = HttpUrl.get(key.origin()).newBuilder().addPathSegments("api/rooms/by-code")
                .addPathSegment(code).build();
        try (Response response = lookupClient.newCall(new Request.Builder().url(url).build()).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("无法更新房间凭证，HTTP " + response.code());
            }
            RoomApi.RoomInfo room = RoomApi.parseRoom(response.body().string());
            if (!key.root().equals(room.roomId()) || room.roomToken() == null) {
                throw new IOException("服务器没有返回匹配的房间凭证");
            }
            return room.roomToken();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("房间凭证响应无效", invalid);
        }
    }
}
