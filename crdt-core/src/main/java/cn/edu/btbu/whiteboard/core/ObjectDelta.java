package cn.edu.btbu.whiteboard.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** 一次对象操作，每个被修改的属性使用此次操作的逻辑版本。 */
public final class ObjectDelta {
    public enum Kind { CREATE_OBJECT, UPDATE_PROPERTIES, DELETE_OBJECT }

    private final String roomId;
    private final String objectId;
    private final Kind kind;
    private final VersionStamp version;
    private final ObjectType type;
    private final Map<ObjectProperty<?>, LwwRegister<?>> properties;

    private ObjectDelta(String roomId, String objectId, Kind kind, VersionStamp version,
                        ObjectType type, Map<ObjectProperty<?>, ?> values) {
        this.roomId = BoardIds.room(roomId);
        this.objectId = BoardIds.uuid(objectId, "objectId");
        this.kind = kind;
        this.version = Objects.requireNonNull(version, "version");
        this.type = type;
        Map<ObjectProperty<?>, LwwRegister<?>> registers = new HashMap<>();
        values.forEach((property, value) -> registers.put(property, property.register(version, value)));
        this.properties = Collections.unmodifiableMap(registers);
    }

    public static ObjectDelta create(String roomId, String objectId, VersionStamp version,
                                     ObjectType type, Map<ObjectProperty<?>, ?> values) {
        if (!values.containsKey(ObjectProperty.POSITION) || !values.containsKey(ObjectProperty.SIZE)) {
            throw new IllegalArgumentException("Creating an object requires its position and size");
        }
        return new ObjectDelta(roomId, objectId, Kind.CREATE_OBJECT, version,
                Objects.requireNonNull(type, "type"), values);
    }

    public static ObjectDelta update(String roomId, String objectId, VersionStamp version,
                                     Map<ObjectProperty<?>, ?> values) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("An update must set at least one property");
        }
        return new ObjectDelta(roomId, objectId, Kind.UPDATE_PROPERTIES, version, null, values);
    }

    public static ObjectDelta delete(String roomId, String objectId, VersionStamp version) {
        return new ObjectDelta(roomId, objectId, Kind.DELETE_OBJECT, version, null, Collections.emptyMap());
    }

    public String getRoomId() {
        return roomId;
    }

    public String getObjectId() {
        return objectId;
    }

    public Kind getKind() {
        return kind;
    }

    public VersionStamp getVersion() {
        return version;
    }

    public ObjectType getType() {
        return type;
    }

    public Map<ObjectProperty<?>, LwwRegister<?>> getProperties() {
        return properties;
    }
}
