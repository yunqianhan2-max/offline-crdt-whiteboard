package cn.edu.btbu.whiteboard.sync;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** 创建联网房间并按房间码查询，统一在指定执行器上交付结果。 */
public final class RoomApi {

    /** 服务端房间码：6 位，去掉易混字符 I/O/0/1，大小写不敏感。 */
    private static final Pattern VALID_CODE =
            Pattern.compile("[2-9A-HJ-NP-Z]{6}", Pattern.CASE_INSENSITIVE);

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final RequestBody EMPTY_BODY = RequestBody.create(JSON, new byte[0]);

    /** 建房/查房结果回调。 */
    public interface RoomCallback {

        void onSuccess(RoomInfo room);

        void onError(RoomError error);
    }

    /** 房间信息：roomId 是内部主键，roomCode 是给人输入的码。 */
    public static final class RoomInfo {

        private final String roomId;
        private final String roomCode;
        private final String roomToken;

        public RoomInfo(String roomId, String roomCode) {
            this(roomId, roomCode, null);
        }

        private RoomInfo(String roomId, String roomCode, String roomToken) {
            this.roomId = roomId;
            this.roomCode = roomCode;
            this.roomToken = roomToken;
        }

        public String roomToken() { return roomToken; }

        public String roomId() {
            return roomId;
        }

        public String roomCode() {
            return roomCode;
        }

        @Override
        public String toString() {
            return "RoomInfo{roomId='" + roomId + "', roomCode='" + roomCode + "'}";
        }
    }

    /** 失败信息：code 用服务端错误码或本地错误码，httpStatus 为 0 表示没到服务端。 */
    public static final class RoomError {

        private final String code;
        private final String message;
        private final int httpStatus;

        public RoomError(String code, String message, int httpStatus) {
            this.code = code;
            this.message = message;
            this.httpStatus = httpStatus;
        }

        public String code() {
            return code;
        }

        public String message() {
            return message;
        }

        public int httpStatus() {
            return httpStatus;
        }

        @Override
        public String toString() {
            return "RoomError{code='" + code + "', message='" + message
                    + "', httpStatus=" + httpStatus + '}';
        }
    }

    private final OkHttpClient client;
    private final String baseUrl;
    private final Executor callbackExecutor;
    private final Consumer<RoomInfo> onRoom;

    public RoomApi(OkHttpClient client, String baseUrl, Executor callbackExecutor) {
        this(client, baseUrl, callbackExecutor, room -> {});
    }

    public RoomApi(OkHttpClient client, String baseUrl, Executor callbackExecutor, Consumer<RoomInfo> onRoom) {
        this.client = client;
        this.onRoom = onRoom;
        this.baseUrl = normalize(baseUrl);
        this.callbackExecutor = callbackExecutor;
    }

    /** 建一个新房；成功回调里带 roomId 与 roomCode。 */
    public void createRoom(RoomCallback callback) {
        Request request = new Request.Builder()
                .url(baseUrl + "/api/rooms")
                .post(EMPTY_BODY)
                .build();
        execute(request, callback);
    }

    /** 按房间码查房；码格式不对时不发请求，直接回调本地错误。 */
    public void findByCode(String code, RoomCallback callback) {
        if (!isValidCode(code)) {
            deliver(callback, null, new RoomError("INVALID_ROOM_CODE",
                    "房间码必须是 6 位字符（不含 I/O/0/1）", 0));
            return;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        Request request = new Request.Builder()
                .url(baseUrl + "/api/rooms/by-code/" + normalized)
                .get()
                .build();
        execute(request, callback);
    }

    // ------------------------------------------------------------ 内部

    private void execute(Request request, RoomCallback callback) {
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                deliver(callback, null, new RoomError("NETWORK_ERROR",
                        "无法连接服务：" + e.getMessage(), 0));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (ResponseBody body = response.body()) {
                    String text = body == null ? "" : body.string();
                    if (response.isSuccessful()) {
                        RoomInfo room = parseRoom(text);
                        onRoom.accept(room);
                        deliver(callback, room, null);
                    } else {
                        deliver(callback, null, parseError(text, response.code()));
                    }
                } catch (IOException | RuntimeException e) {
                    deliver(callback, null, new RoomError("BAD_RESPONSE",
                            "服务返回无法解析：" + e.getMessage(), response.code()));
                }
            }
        });
    }

    private void deliver(RoomCallback callback, RoomInfo room, RoomError error) {
        callbackExecutor.execute(() -> {
            if (error != null) {
                callback.onError(error);
            } else {
                callback.onSuccess(room);
            }
        });
    }

    /** 房间码格式校验（与服务端 {@code RoomService} 一致）。 */
    public static boolean isValidCode(String code) {
        return code != null && VALID_CODE.matcher(code.trim()).matches();
    }

    /** 解析成功响应。 */
    public static RoomInfo parseRoom(String json) {
        try {
            JSONObject object = new JSONObject(json);
            String roomId = object.getString("roomId");
            String roomCode = object.getString("roomCode");
            if (roomId.trim().isEmpty() || roomCode.trim().isEmpty()) {
                throw new JSONException("roomId/roomCode 为空");
            }
            String token = object.optString("roomToken", null);
            if (token != null && !token.matches("[A-Za-z0-9_-]{43}")) {
                throw new JSONException("房间凭证格式错误");
            }
            return new RoomInfo(roomId, roomCode, token);
        } catch (JSONException e) {
            throw new IllegalArgumentException("房间响应缺少 roomId/roomCode: " + e.getMessage(), e);
        }
    }

    /** 解析错误响应；不是 JSON 时退化成 HTTP 状态码。 */
    public static RoomError parseError(String body, int httpStatus) {
        try {
            JSONObject object = new JSONObject(body);
            String code = object.optString("code", "HTTP_" + httpStatus);
            String message = object.optString("message", "服务返回 HTTP " + httpStatus);
            return new RoomError(code, message, httpStatus);
        } catch (JSONException e) {
            return new RoomError("HTTP_" + httpStatus, "服务返回 HTTP " + httpStatus, httpStatus);
        }
    }

    private static String normalize(String url) {
        if (url == null || url.trim().isEmpty()) {
            throw new IllegalArgumentException("服务地址不能为空");
        }
        String trimmed = url.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
