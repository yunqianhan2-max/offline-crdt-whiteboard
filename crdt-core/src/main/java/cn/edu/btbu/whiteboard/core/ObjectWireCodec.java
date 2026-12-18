package cn.edu.btbu.whiteboard.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.edu.btbu.whiteboard.core.ObjectProperty.*;

/** Stable, versioned object operation payload shared by SQLite and the network. */
public final class ObjectWireCodec {
    public static final int MAX_PAYLOAD = 96 * 1024;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final Map<String, ObjectProperty<?>> FIELDS = new LinkedHashMap<>();

    static {
        FIELDS.put("position", POSITION);
        FIELDS.put("size", SIZE);
        FIELDS.put("rotation", ROTATION);
        FIELDS.put("layer", Z_ORDER);
        FIELDS.put("color", COLOR);
        FIELDS.put("text", TEXT);
        FIELDS.put("locked", LOCKED);
        FIELDS.put("visible", VISIBLE);
        FIELDS.put("fontSize", FONT_SIZE);
        FIELDS.put("path", PATH);
        FIELDS.put("lineWidth", LINE_WIDTH);
        FIELDS.put("textColor", TEXT_COLOR);
    }

    private ObjectWireCodec() {}

    public static String encode(ObjectDelta delta) {
        JsonObject properties = new JsonObject();
        FIELDS.forEach((name, property) -> {
            LwwRegister<?> register = delta.getProperties().get(property);
            if (register != null) properties.add(name, writeValue(register.getValue()));
        });
        if (properties.size() != delta.getProperties().size()) throw new IllegalArgumentException("Unknown property");
        JsonObject payload = new JsonObject();
        payload.addProperty("version", 1);
        payload.addProperty("kind", delta.getKind().name());
        payload.addProperty("id", delta.getObjectId());
        payload.add("properties", properties);
        if (delta.getType() != null) payload.addProperty("type", delta.getType().name());
        String encoded = payload.toString();
        if (encoded.length() > MAX_PAYLOAD) throw new IllegalArgumentException("Object payload too large");
        return encoded;
    }

    private static JsonElement writeValue(Object value) {
        if (value instanceof Position) {
            Position position = (Position) value;
            return pair(position.getX(), position.getY());
        }
        if (value instanceof Size) {
            Size size = (Size) value;
            return pair(size.getWidth(), size.getHeight());
        }
        if (value instanceof Number) return new JsonPrimitive((Number) value);
        if (value instanceof Boolean) return new JsonPrimitive((Boolean) value);
        return new JsonPrimitive((String) value);
    }

    private static JsonArray pair(float first, float second) {
        JsonArray values = new JsonArray();
        values.add(first);
        values.add(second);
        return values;
    }

    public static ObjectDelta decode(String room, long counter, String device, String payload) {
        if (payload == null || payload.length() > MAX_PAYLOAD) throw new IllegalArgumentException("Invalid payload");
        try {
            JsonObject json = JSON.fromJson(payload, JsonObject.class);
            if (json.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unknown object version");
            String id = json.get("id").getAsString();
            VersionStamp stamp = new VersionStamp(counter, device);
            ObjectDelta.Kind kind = ObjectDelta.Kind.valueOf(json.get("kind").getAsString());
            Map<ObjectProperty<?>, Object> values = new HashMap<>();
            json.getAsJsonObject("properties").entrySet().forEach(entry -> {
                ObjectProperty<?> property = FIELDS.get(entry.getKey());
                if (property == null) throw new IllegalArgumentException("Unknown property");
                values.put(property, readValue(property, entry.getValue()));
            });
            switch (kind) {
                case CREATE_OBJECT:
                    ObjectType type = ObjectType.valueOf(json.get("type").getAsString());
                    return ObjectDelta.create(room, id, stamp, type, values);
                case UPDATE_PROPERTIES:
                    return ObjectDelta.update(room, id, stamp, values);
                case DELETE_OBJECT:
                    if (!values.isEmpty()) throw new IllegalArgumentException("Invalid delete");
                    return ObjectDelta.delete(room, id, stamp);
                default: throw new IllegalArgumentException("Unknown kind");
            }
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Invalid object operation", failure);
        }
    }

    private static Object readValue(ObjectProperty<?> property, JsonElement value) {
        if (property == POSITION || property == SIZE) {
            JsonArray pair = value.getAsJsonArray();
            if (pair.size() != 2) throw new IllegalArgumentException("Invalid point or size");
            float x = pair.get(0).getAsFloat(), y = pair.get(1).getAsFloat();
            return property == POSITION ? new Position(x, y) : new Size(x, y);
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (property == COLOR || property == TEXT_COLOR || property == Z_ORDER) {
            if (!primitive.isNumber()) throw new IllegalArgumentException("Expected an integer");
            return primitive.getAsBigDecimal().intValueExact();
        }
        if (property == ROTATION || property == LINE_WIDTH || property == FONT_SIZE) {
            if (!primitive.isNumber()) throw new IllegalArgumentException("Expected a number");
            return primitive.getAsFloat();
        }
        if (property == VISIBLE || property == LOCKED) {
            if (!primitive.isBoolean()) throw new IllegalArgumentException("Expected a boolean");
            return primitive.getAsBoolean();
        }
        if (!primitive.isString()) throw new IllegalArgumentException("Expected text");
        String text = primitive.getAsString();
        if (property == PATH) validatePath(text);
        else if (text.length() > 1500) throw new IllegalArgumentException("Object text too long");
        return text;
    }

    private static void validatePath(String path) {
        if (path.isEmpty()) return;
        String[] values = path.split(",", -1);
        if (values.length > 4096 || values.length % 2 != 0) throw new IllegalArgumentException("Invalid path");
        for (String value : values) {
            float coordinate = Float.parseFloat(value);
            if (!Float.isFinite(coordinate) || coordinate < 0 || coordinate > 2_000_000) {
                throw new IllegalArgumentException("Invalid path coordinate");
            }
        }
    }
}
