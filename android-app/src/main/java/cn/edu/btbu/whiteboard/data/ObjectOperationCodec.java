package cn.edu.btbu.whiteboard.data;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectProperty;
import cn.edu.btbu.whiteboard.core.ObjectType;
import cn.edu.btbu.whiteboard.core.VersionStamp;
import cn.edu.btbu.whiteboard.data.db.ObjectOperationEntity;

/** Stable wire names for the versioned object operation payload stored in Room. */
final class ObjectOperationCodec {
    private ObjectOperationCodec() { }

    private static final class Field {
        final ObjectProperty<?> property;
        final Encoder encode;
        final Decoder decode;

        Field(ObjectProperty<?> property, Encoder encode, Decoder decode) {
            this.property = property;
            this.encode = encode;
            this.decode = decode;
        }
    }

    private interface Encoder {
        Object apply(Object value) throws JSONException;
    }

    private interface Decoder {
        Object read(JSONObject value, String key) throws JSONException;
    }

    private static final Map<String, Field> FIELDS = fields();

    private static Map<String, Field> fields() {
        Map<String, Field> result = new java.util.LinkedHashMap<>();
        result.put("position", new Field(ObjectProperty.POSITION, value -> {
            ObjectProperty.Position point = (ObjectProperty.Position) value;
            return new JSONArray().put((double) point.getX()).put((double) point.getY());
        }, (json, key) -> {
            JSONArray point = json.getJSONArray(key);
            return new ObjectProperty.Position((float) point.getDouble(0), (float) point.getDouble(1));
        }));
        result.put("size", new Field(ObjectProperty.SIZE, value -> {
            ObjectProperty.Size size = (ObjectProperty.Size) value;
            return new JSONArray().put((double) size.getWidth()).put((double) size.getHeight());
        }, (json, key) -> {
            JSONArray size = json.getJSONArray(key);
            return new ObjectProperty.Size((float) size.getDouble(0), (float) size.getDouble(1));
        }));
        result.put("rotation", scalar(ObjectProperty.ROTATION, (json, key) -> (float) json.getDouble(key)));
        result.put("layer", scalar(ObjectProperty.Z_ORDER, JSONObject::getInt));
        result.put("color", scalar(ObjectProperty.COLOR, JSONObject::getInt));
        result.put("text", scalar(ObjectProperty.TEXT, JSONObject::getString));
        result.put("locked", scalar(ObjectProperty.LOCKED, JSONObject::getBoolean));
        result.put("visible", scalar(ObjectProperty.VISIBLE, JSONObject::getBoolean));
        result.put("fontSize", scalar(ObjectProperty.FONT_SIZE, (json, key) -> (float) json.getDouble(key)));
        result.put("path", scalar(ObjectProperty.PATH, JSONObject::getString));
        result.put("lineWidth", scalar(ObjectProperty.LINE_WIDTH, (json, key) -> (float) json.getDouble(key)));
        result.put("textColor", scalar(ObjectProperty.TEXT_COLOR, JSONObject::getInt));
        return Collections.unmodifiableMap(result);
    }

    private static Field scalar(ObjectProperty<?> property, Decoder read) {
        return new Field(property, value -> value, read);
    }

    static ObjectOperationEntity encode(ObjectDelta delta) {
        try {
            JSONObject properties = new JSONObject();
            for (Map.Entry<String, Field> entry : FIELDS.entrySet()) {
                Field field = entry.getValue();
                var register = delta.getProperties().get(field.property);
                if (register != null) properties.put(entry.getKey(), field.encode.apply(register.getValue()));
            }
            if (properties.length() != delta.getProperties().size()) {
                throw new IllegalArgumentException("Unmapped object property");
            }
            JSONObject payload = new JSONObject().put("version", 1)
                    .put("kind", delta.getKind().name()).put("id", delta.getObjectId())
                    .put("properties", properties);
            if (delta.getType() != null) payload.put("type", delta.getType().name());
            return new ObjectOperationEntity(delta.getRoomId(), delta.getVersion().getCounter(),
                    delta.getVersion().getDeviceId(), payload.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid object operation", exception);
        }
    }

    static ObjectDelta decode(ObjectOperationEntity row) {
        try {
            JSONObject json = new JSONObject(row.payload);
            if (json.getInt("version") != 1) throw new JSONException("Unknown object payload version");
            String id = json.getString("id");
            VersionStamp stamp = new VersionStamp(row.counter, row.deviceId);
            ObjectDelta.Kind kind = ObjectDelta.Kind.valueOf(json.getString("kind"));
            Map<ObjectProperty<?>, Object> values = new HashMap<>();
            JSONObject properties = json.getJSONObject("properties");
            for (var keys = properties.keys(); keys.hasNext();) {
                String key = keys.next();
                Field field = FIELDS.get(key);
                if (field == null) throw new JSONException("Unknown object property " + key);
                values.put(field.property, field.decode.read(properties, key));
            }
            switch (kind) {
                case CREATE_OBJECT:
                    return ObjectDelta.create(row.boardId, id, stamp,
                            ObjectType.valueOf(json.getString("type")), values);
                case UPDATE_PROPERTIES:
                    return ObjectDelta.update(row.boardId, id, stamp, values);
                case DELETE_OBJECT:
                    return ObjectDelta.delete(row.boardId, id, stamp);
                default:
                    throw new IllegalArgumentException("Unsupported object delta");
            }
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Unreadable object operation", exception);
        }
    }
}
