package cn.edu.btbu.whiteboard.sync;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import cn.edu.btbu.whiteboard.data.BoardLimits;
import cn.edu.btbu.whiteboard.data.model.AckMessage;
import cn.edu.btbu.whiteboard.data.model.BoardUpdate;
import cn.edu.btbu.whiteboard.data.model.OpType;
import cn.edu.btbu.whiteboard.data.model.RejectMessage;
import cn.edu.btbu.whiteboard.data.model.RoomSnapshot;
import cn.edu.btbu.whiteboard.data.model.Stroke;
import cn.edu.btbu.whiteboard.data.model.StrokePoint;

/**
 * 张16 配套 · 同步消息的 JSON 编解码（<b>临时实现</b>）。
 *
 * <p>按 {@code docs/protocol.md} v1 和 {@code docs/fixtures/} 三份样例实现。
 * 正式版应由韩14 的 {@code crdt-core.SyncMessageCodec} 统一提供，
 * 本类只是把链路先跑通；届时只替换 {@code SyncClient} 的依赖，接口不变。</p>
 *
 * <p>关键约束（协议原文）：</p>
 * <ul>
 *   <li>每条消息含整数 {@code version: 1}、大写 {@code type}、字符串 {@code roomId}；</li>
 *   <li>{@code strokeId}/{@code deviceId} 是固定小写 UUID，{@code opId} 是「UUID:计数」；</li>
 *   <li>{@code points} 是 0–1000 的<b>整数</b>坐标对，编解码时四舍五入并夹到边界；</li>
 *   <li>ADD 内层 {@code stroke} 的 {@code deviceId}/{@code orderCounter} 必须等于外层；</li>
 *   <li>ACK <b>只有</b> {@code roomId} 和 {@code opId}（没有 payloadHash）。</li>
 * </ul>
 */
public final class ProtocolCodec {

    public static final int VERSION = 1;

    public static final String TYPE_JOIN = "JOIN";
    public static final String TYPE_SNAPSHOT = "SNAPSHOT";
    public static final String TYPE_UPDATE = "UPDATE";
    public static final String TYPE_ACK = "ACK";
    public static final String TYPE_ERROR = "ERROR";
    public static final String TYPE_REJECT = "REJECT";

    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern OP_ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}:[1-9][0-9]*");

    private static final int COORD_MIN = 0;
    private static final int COORD_MAX = 1000;

    private ProtocolCodec() {
    }

    // ------------------------------------------------------------ 编码

    /** JOIN：{@code {"version":1,"type":"JOIN","roomId":"42","deviceId":"<uuid>"}} */
    public static String encodeJoin(String roomId, String deviceId) throws ProtocolException {
        try {
            JSONObject root = new JSONObject();
            root.put("version", VERSION);
            root.put("type", TYPE_JOIN);
            root.put("roomId", requireText(roomId, "roomId"));
            root.put("deviceId", requireUuid(deviceId, "deviceId"));
            return root.toString();
        } catch (JSONException e) {
            throw new IllegalStateException("JOIN 编码失败", e);
        }
    }

    /** UPDATE：手机提交一条操作时使用（补发时内容不变，只重发）。 */
    public static String encodeUpdate(BoardUpdate update) throws ProtocolException {
        if (update == null) {
            throw new ProtocolException("UPDATE 不能为空");
        }
        try {
            JSONObject root = new JSONObject();
            root.put("version", VERSION);
            root.put("type", TYPE_UPDATE);
            root.put("roomId", update.roomId());
            root.put("opId", update.opId());
            root.put("deviceId", deviceIdOfOpId(update.opId()));
            root.put("counter", update.counter());
            JSONObject delta = new JSONObject();
            if (update.type() == OpType.ADD) {
                delta.put("kind", "ADD");
                delta.put("stroke", encodeStroke(update.stroke()));
            } else {
                delta.put("kind", "ERASE");
                JSONArray ids = new JSONArray();
                for (String id : update.erasedStrokeIds()) {
                    ids.put(id);
                }
                delta.put("strokeIds", ids);
            }
            root.put("delta", delta);
            return root.toString();
        } catch (JSONException e) {
            throw new ProtocolException("UPDATE 编码失败: " + e.getMessage(), e);
        }
    }

    private static JSONObject encodeStroke(Stroke stroke) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("strokeId", stroke.strokeId());
        json.put("deviceId", stroke.deviceId());
        json.put("orderCounter", stroke.counter());
        json.put("colorArgb", stroke.color());
        json.put("width", (double) stroke.width());
        JSONArray points = new JSONArray();
        for (StrokePoint point : stroke.points()) {
            JSONArray pair = new JSONArray();
            pair.put(toWireCoordinate(point.x()));
            pair.put(toWireCoordinate(point.y()));
            points.put(pair);
        }
        json.put("points", points);
        return json;
    }

    /** 逻辑画布坐标：四舍五入取整并限制在 0–1000（协议第 9 行）。 */
    static int toWireCoordinate(float value) {
        int rounded = Math.round(value);
        if (rounded < COORD_MIN) {
            return COORD_MIN;
        }
        return Math.min(rounded, COORD_MAX);
    }

    // ------------------------------------------------------------ 解码

    /** 读出消息类型；未知类型返回原字符串，供调用方忽略。 */
    public static String messageType(String raw) throws ProtocolException {
        try {
            return root(raw).getString("type");
        } catch (JSONException e) {
            throw new ProtocolException("消息缺少 type: " + e.getMessage(), e);
        }
    }

    /** 解 SNAPSHOT；同时校验体积上限与“计数覆盖所有笔迹”。 */
    public static RoomSnapshot decodeSnapshot(String raw) throws ProtocolException {
        JSONObject root = expect(raw, TYPE_SNAPSHOT);
        long byteSize = raw.getBytes(StandardCharsets.UTF_8).length;
        if (byteSize > BoardLimits.MAX_SNAPSHOT_BYTES) {
            throw new ProtocolException("快照超过 " + BoardLimits.MAX_SNAPSHOT_BYTES + " 字节上限");
        }
        try {
            String roomId = requireText(root.getString("roomId"), "roomId");
            JSONObject state = root.getJSONObject("state");
            JSONArray strokeArray = state.getJSONArray("strokes");
            List<Stroke> strokes = new ArrayList<>(strokeArray.length());
            long maxStrokeCounter = 0L;
            for (int i = 0; i < strokeArray.length(); i++) {
                Stroke stroke = decodeStroke(strokeArray.getJSONObject(i));
                strokes.add(stroke);
                maxStrokeCounter = Math.max(maxStrokeCounter, stroke.counter());
            }
            JSONArray tombstoneArray = state.getJSONArray("tombstones");
            Set<String> erased = new LinkedHashSet<>();
            for (int i = 0; i < tombstoneArray.length(); i++) {
                erased.add(requireUuid(tombstoneArray.getString(i), "tombstones[]"));
            }
            long maxSeenCounter = state.getLong("maxSeenCounter");
            if (maxSeenCounter < 0) {
                throw new ProtocolException("maxSeenCounter 不能为负数");
            }
            if (maxSeenCounter < maxStrokeCounter) {
                throw new ProtocolException("maxSeenCounter 未覆盖快照内笔迹的计数");
            }
            return new RoomSnapshot(roomId, VERSION, strokes, erased, maxSeenCounter, byteSize);
        } catch (JSONException e) {
            throw new ProtocolException("SNAPSHOT 字段不合法: " + e.getMessage(), e);
        }
    }

    /** 解 UPDATE（ADD 或 ERASE）。 */
    public static BoardUpdate decodeUpdate(String raw) throws ProtocolException {
        JSONObject root = expect(raw, TYPE_UPDATE);
        try {
            String roomId = requireText(root.getString("roomId"), "roomId");
            String opId = requireOpId(root.getString("opId"));
            String deviceId = requireUuid(root.getString("deviceId"), "deviceId");
            long counter = root.getLong("counter");
            if (counter <= 0L) {
                throw new ProtocolException("counter 必须是正整数");
            }
            if (!opId.equals(BoardLimits.opId(deviceId, counter))) {
                throw new ProtocolException("opId 与 deviceId/counter 不一致: " + opId);
            }
            JSONObject delta = root.getJSONObject("delta");
            String kind = delta.getString("kind");
            if ("ADD".equals(kind)) {
                Stroke stroke = decodeStroke(delta.getJSONObject("stroke"));
                if (!stroke.deviceId().equals(deviceId)) {
                    throw new ProtocolException("ADD 内层 deviceId 与外层不一致");
                }
                if (stroke.counter() != counter) {
                    throw new ProtocolException("ADD 内层 orderCounter 与外层 counter 不一致");
                }
                return BoardUpdate.add(roomId, opId, counter, stroke, null);
            }
            if ("ERASE".equals(kind)) {
                JSONArray ids = delta.getJSONArray("strokeIds");
                if (ids.length() == 0) {
                    throw new ProtocolException("ERASE 至少要有一个编号");
                }
                List<String> target = new ArrayList<>(ids.length());
                for (int i = 0; i < ids.length(); i++) {
                    target.add(requireUuid(ids.getString(i), "strokeIds[]"));
                }
                return BoardUpdate.erase(roomId, opId, counter, target, null);
            }
            throw new ProtocolException("未知的 delta.kind: " + kind);
        } catch (JSONException e) {
            throw new ProtocolException("UPDATE 字段不合法: " + e.getMessage(), e);
        }
    }

    /** 解 ACK：协议里只有 roomId + opId。 */
    public static AckMessage decodeAck(String raw) throws ProtocolException {
        JSONObject root = expect(raw, TYPE_ACK);
        try {
            String roomId = requireText(root.getString("roomId"), "roomId");
            String opId = requireOpId(root.getString("opId"));
            // AckMessage 由共享数据层定义，只有 roomId + opId 两个字段（协议 v1）。
            return new AckMessage(roomId, opId);
        } catch (JSONException e) {
            throw new ProtocolException("ACK 字段不合法: " + e.getMessage(), e);
        }
    }

    /** 解 REJECT；code/reason 取不到时用空串，retryable 缺省按 false。 */
    public static RejectMessage decodeReject(String raw) throws ProtocolException {
        JSONObject root = expect(raw, TYPE_REJECT);
        try {
            String roomId = requireText(root.getString("roomId"), "roomId");
            String opId = requireOpId(root.getString("opId"));
            String code = root.optString("code", "");
            String reason = root.optString("reason", "");
            boolean retryable = root.optBoolean("retryable", false);
            return new RejectMessage(roomId, opId, code, reason, retryable);
        } catch (JSONException e) {
            throw new ProtocolException("REJECT 字段不合法: " + e.getMessage(), e);
        }
    }

    /** 解 ERROR 的可读信息（协议未冻结字段，取 message/reason 兜底）。 */
    public static String decodeErrorMessage(String raw) {
        try {
            JSONObject root = new JSONObject(raw);
            String message = root.optString("message", "");
            if (!message.isEmpty()) {
                return message;
            }
            String reason = root.optString("reason", "");
            if (!reason.isEmpty()) {
                return reason;
            }
            return root.optString("code", "服务端返回 ERROR");
        } catch (JSONException e) {
            return "服务端返回 ERROR（无法解析）";
        }
    }

    // ------------------------------------------------------------ 内部

    private static Stroke decodeStroke(JSONObject json) throws JSONException, ProtocolException {
        String strokeId = requireUuid(json.getString("strokeId"), "strokeId");
        String deviceId = requireUuid(json.getString("deviceId"), "deviceId");
        long orderCounter = json.getLong("orderCounter");
        if (orderCounter <= 0L) {
            throw new ProtocolException("orderCounter 必须是正整数");
        }
        int colorArgb = json.getInt("colorArgb");
        double width = json.getDouble("width");
        if (!(width > 0) || Double.isInfinite(width)) {
            throw new ProtocolException("width 必须是正的有限数");
        }
        JSONArray points = json.getJSONArray("points");
        if (points.length() == 0) {
            throw new ProtocolException("笔迹至少要有一个点");
        }
        List<StrokePoint> decoded = new ArrayList<>(points.length());
        for (int i = 0; i < points.length(); i++) {
            JSONArray pair = points.getJSONArray(i);
            int x = pair.getInt(0);
            int y = pair.getInt(1);
            if (x < COORD_MIN || x > COORD_MAX || y < COORD_MIN || y > COORD_MAX) {
                throw new ProtocolException("坐标越界: [" + x + ", " + y + "]");
            }
            decoded.add(new StrokePoint(x, y));
        }
        return new Stroke(strokeId, deviceId, orderCounter, colorArgb, (float) width, decoded);
    }

    private static JSONObject root(String raw) throws ProtocolException {
        if (raw == null || raw.isEmpty()) {
            throw new ProtocolException("消息为空");
        }
        try {
            JSONObject root = new JSONObject(raw);
            int version = root.getInt("version");
            if (version != VERSION) {
                throw new ProtocolException("不支持的协议版本: " + version);
            }
            requireText(root.getString("type"), "type");
            requireText(root.getString("roomId"), "roomId");
            return root;
        } catch (JSONException e) {
            throw new ProtocolException("消息不是合法 JSON: " + e.getMessage(), e);
        }
    }

    private static JSONObject expect(String raw, String expectedType) throws ProtocolException {
        JSONObject root = root(raw);
        String type = root.optString("type", "");
        if (!expectedType.equals(type)) {
            throw new ProtocolException("期望 " + expectedType + "，实际 " + type);
        }
        return root;
    }

    private static String requireText(String value, String field) throws ProtocolException {
        if (value == null || value.trim().isEmpty()) {
            throw new ProtocolException(field + " 不能为空");
        }
        return value;
    }

    private static String requireUuid(String value, String field) throws ProtocolException {
        if (value == null || !UUID_TEXT.matcher(value).matches()) {
            throw new ProtocolException(field + " 必须是固定小写 UUID: " + value);
        }
        return value;
    }

    private static String requireOpId(String value) throws ProtocolException {
        if (value == null || !OP_ID.matcher(value).matches()) {
            throw new ProtocolException("opId 必须是「UUID:计数」: " + value);
        }
        return value;
    }

    static String deviceIdOfOpId(String opId) throws ProtocolException {
        requireOpId(opId);
        return opId.substring(0, opId.indexOf(':'));
    }

    /** 测试与调试用：把一组点编码成协议数组文本。 */
    public static String encodePointsForTest(List<StrokePoint> points) {
        JSONArray array = new JSONArray();
        for (StrokePoint point : points) {
            JSONArray pair = new JSONArray();
            pair.put(toWireCoordinate(point.x()));
            pair.put(toWireCoordinate(point.y()));
            array.put(pair);
        }
        return array.toString();
    }

    /** 稳定的空快照文本，便于测试。 */
    public static String emptySnapshotJson(String roomId) {
        return "{\"version\":1,\"type\":\"SNAPSHOT\",\"roomId\":\"" + roomId
                + "\",\"state\":{\"strokes\":[],\"tombstones\":[],\"maxSeenCounter\":0}}";
    }

    static List<Stroke> unmodifiable(List<Stroke> strokes) {
        return Collections.unmodifiableList(new ArrayList<>(strokes));
    }
}
