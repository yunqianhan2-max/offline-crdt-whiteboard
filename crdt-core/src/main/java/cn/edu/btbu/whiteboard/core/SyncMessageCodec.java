package cn.edu.btbu.whiteboard.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/** 同步协议 v1 的 WebSocket 文本帧。校验失败时抛出 IllegalArgumentException。 */
public final class SyncMessageCodec {
    public static final int MAX_UPDATE_BYTES = 64 * 1024;
    public static final int MAX_SNAPSHOT_BYTES = 16 * 1024 * 1024;
    public static final int MAX_ERASE_IDS = 100;
    public static final int MAX_STROKES = 500;
    public static final int MAX_TOMBSTONES = 500;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private SyncMessageCodec() {}

    public enum Type { JOIN, UPDATE, SNAPSHOT, ACK }

    /** 根据 type 读取对应字段。UPDATE 和 SNAPSHOT 直接返回共享 CRDT 模型。 */
    public static final class Message {
        public final Type type;
        public final String roomId;
        public final String deviceId;
        public final String opId;
        public final InkDelta update;
        public final BoardState snapshot;

        private Message(Type type, String roomId, String deviceId, String opId,
                        InkDelta update, BoardState snapshot) {
            this.type = type;
            this.roomId = roomId;
            this.deviceId = deviceId;
            this.opId = opId;
            this.update = update;
            this.snapshot = snapshot;
        }
    }

    public static Message decode(String text) {
        if (text == null || text.length() > MAX_SNAPSHOT_BYTES) {
            throw new IllegalArgumentException("Missing or oversized frame");
        }
        int size = text.getBytes(StandardCharsets.UTF_8).length;
        checkSize(size, MAX_SNAPSHOT_BYTES);
        JsonElement root;
        try {
            root = JSON.fromJson(text, JsonElement.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Invalid JSON frame", e);
        }
        JsonObject frame = object(root, "frame");
        if (integer(frame.get("version"), "version") != 1) {
            throw new IllegalArgumentException("Unsupported protocol version");
        }
        Type type = Type.valueOf(string(frame.get("type"), "type"));
        String room = BoardIds.room(string(frame.get("roomId"), "roomId"));
        if (type == Type.SNAPSHOT) {
            BoardState state = readSnapshot(room, object(frame.get("state"), "state"));
            return new Message(type, room, null, null, null, state);
        }
        checkSize(size, MAX_UPDATE_BYTES);
        switch (type) {
            case JOIN:
                String author = BoardIds.uuid(string(frame.get("deviceId"), "deviceId"), "deviceId");
                return new Message(type, room, author, null, null, null);
            case ACK:
                String opId = checkOpId(string(frame.get("opId"), "opId"));
                return new Message(type, room, null, opId, null, null);
            case UPDATE:
                InkDelta update = readUpdate(room, frame);
                return new Message(type, room, update.getDeviceId(), update.getOpId(), update, null);
            default:
                throw new AssertionError(type);
        }
    }

    public static String encodeJoin(String roomId, String deviceId) {
        JsonObject frame = frame(Type.JOIN, roomId);
        frame.addProperty("deviceId", BoardIds.uuid(deviceId, "deviceId"));
        return encode(frame, MAX_UPDATE_BYTES);
    }

    public static String encodeAck(String roomId, String opId) {
        JsonObject frame = frame(Type.ACK, roomId);
        frame.addProperty("opId", checkOpId(opId));
        return encode(frame, MAX_UPDATE_BYTES);
    }

    public static String encodeUpdate(InkDelta update) {
        JsonObject frame = frame(Type.UPDATE, update.getRoomId());
        frame.addProperty("opId", update.getOpId());
        frame.addProperty("deviceId", update.getDeviceId());
        frame.addProperty("counter", update.getCounter());
        JsonObject delta = new JsonObject();
        delta.addProperty("kind", update.getKind().name());
        if (update.getKind() == InkDelta.Kind.ADD) {
            delta.add("stroke", writeStroke(update.getStroke()));
        } else {
            checkSize(update.getErasedStrokeIds().size(), MAX_ERASE_IDS);
            delta.add("strokeIds", writeIds(update.getErasedStrokeIds()));
        }
        frame.add("delta", delta);
        return encode(frame, MAX_UPDATE_BYTES);
    }

    public static String encodeSnapshot(BoardState snapshot) {
        checkSize(snapshot.getStrokes().size(), MAX_STROKES);
        checkSize(snapshot.getTombstones().size(), MAX_TOMBSTONES);
        JsonObject frame = frame(Type.SNAPSHOT, snapshot.getRoomId());
        JsonArray strokes = new JsonArray();
        for (InkStroke stroke : new TreeMap<>(snapshot.getStrokes()).values()) {
            strokes.add(writeStroke(stroke));
        }
        JsonObject state = new JsonObject();
        state.add("strokes", strokes);
        state.add("tombstones", writeIds(snapshot.getTombstones()));
        state.addProperty("maxSeenCounter", snapshot.getMaxSeenCounter());
        frame.add("state", state);
        return encode(frame, MAX_SNAPSHOT_BYTES);
    }

    private static InkDelta readUpdate(String room, JsonObject frame) {
        String device = string(frame.get("deviceId"), "deviceId");
        long counter = integer(frame.get("counter"), "counter");
        JsonObject body = object(frame.get("delta"), "delta");
        InkDelta.Kind kind = InkDelta.Kind.valueOf(string(body.get("kind"), "kind"));
        InkDelta update;
        if (kind == InkDelta.Kind.ADD) {
            update = InkDelta.add(room, readStroke(object(body.get("stroke"), "stroke")));
        } else {
            update = InkDelta.erase(room, device, counter, readIds(body, "strokeIds", MAX_ERASE_IDS));
        }
        if (!device.equals(update.getDeviceId()) || counter != update.getCounter()
                || !update.getOpId().equals(string(frame.get("opId"), "opId"))) {
            throw new IllegalArgumentException("UPDATE identifiers or counters disagree");
        }
        return update;
    }

    private static BoardState readSnapshot(String room, JsonObject state) {
        JsonArray values = array(state.get("strokes"), "strokes");
        checkSize(values.size(), MAX_STROKES);
        List<InkStroke> strokes = new ArrayList<>(values.size());
        for (JsonElement value : values) {
            strokes.add(readStroke(object(value, "stroke")));
        }
        return MergeEngine.fromSnapshot(room, strokes, readIds(state, "tombstones", MAX_TOMBSTONES),
                integer(state.get("maxSeenCounter"), "maxSeenCounter"));
    }

    private static InkStroke readStroke(JsonObject stroke) {
        JsonArray values = array(stroke.get("points"), "points");
        List<InkPoint> points = new ArrayList<>(values.size());
        for (JsonElement value : values) {
            JsonArray pair = array(value, "point");
            if (pair.size() != 2) {
                throw new IllegalArgumentException("A point requires x and y");
            }
            points.add(new InkPoint(int32(pair.get(0), "x"), int32(pair.get(1), "y")));
        }
        return new InkStroke(string(stroke.get("strokeId"), "strokeId"),
                string(stroke.get("deviceId"), "deviceId"), integer(stroke.get("orderCounter"), "orderCounter"),
                int32(stroke.get("colorArgb"), "colorArgb"), number(stroke.get("width"), "width").getAsFloat(), points);
    }

    private static JsonObject writeStroke(InkStroke stroke) {
        JsonObject value = new JsonObject();
        value.addProperty("strokeId", stroke.getStrokeId());
        value.addProperty("deviceId", stroke.getDeviceId());
        value.addProperty("orderCounter", stroke.getOrderCounter());
        value.addProperty("colorArgb", stroke.getColorArgb());
        value.addProperty("width", stroke.getWidth());
        JsonArray points = new JsonArray();
        for (InkPoint point : stroke.getPoints()) {
            JsonArray pair = new JsonArray();
            pair.add(point.getX());
            pair.add(point.getY());
            points.add(pair);
        }
        value.add("points", points);
        return value;
    }

    private static List<String> readIds(JsonObject parent, String key, int limit) {
        JsonArray values = array(parent.get(key), key);
        checkSize(values.size(), limit);
        List<String> ids = new ArrayList<>(values.size());
        for (JsonElement id : values) {
            ids.add(string(id, key));
        }
        return ids;
    }

    private static JsonArray writeIds(Collection<String> ids) {
        JsonArray values = new JsonArray();
        for (String id : new TreeSet<>(ids)) {
            values.add(id);
        }
        return values;
    }

    private static String checkOpId(String id) {
        if (id == null || id.length() < 38 || id.length() > 56 || id.charAt(36) != ':') {
            throw new IllegalArgumentException("Invalid opId");
        }
        BoardIds.uuid(id.substring(0, 36), "opId device");
        String suffix = id.substring(37);
        long counter = Long.parseLong(suffix);
        if (counter < 1 || !Long.toString(counter).equals(suffix)) {
            throw new IllegalArgumentException("Invalid opId counter");
        }
        return id;
    }

    private static JsonObject frame(Type type, String roomId) {
        JsonObject value = new JsonObject();
        value.addProperty("version", 1);
        value.addProperty("type", type.name());
        value.addProperty("roomId", BoardIds.room(roomId));
        return value;
    }

    private static String encode(JsonObject frame, int limit) {
        String text = JSON.toJson(frame);
        checkSize(text.getBytes(StandardCharsets.UTF_8).length, limit);
        return text;
    }

    private static void checkSize(int size, int limit) {
        if (size > limit) {
            throw new IllegalArgumentException("Size " + size + " exceeds " + limit);
        }
    }

    private static JsonObject object(JsonElement value, String field) {
        if (value == null || !value.isJsonObject()) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        return value.getAsJsonObject();
    }

    private static JsonArray array(JsonElement value, String field) {
        if (value == null || !value.isJsonArray()) {
            throw new IllegalArgumentException(field + " must be an array");
        }
        return value.getAsJsonArray();
    }

    private static String string(JsonElement value, String field) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return value.getAsString();
    }

    private static JsonElement number(JsonElement value, String field) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return value;
    }

    private static long integer(JsonElement value, String field) {
        return Long.parseLong(number(value, field).getAsString());
    }

    private static int int32(JsonElement value, String field) {
        return Integer.parseInt(number(value, field).getAsString());
    }
}
