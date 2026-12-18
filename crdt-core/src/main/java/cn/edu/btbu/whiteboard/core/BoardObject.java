package cn.edu.btbu.whiteboard.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** 一个对象的不可变状态。乱序到达的属性会保留到创建操作抵达。 */
public final class BoardObject {
    private final String objectId;
    private final ObjectType type;
    private final VersionStamp creationVersion;
    private final Map<ObjectProperty<?>, LwwRegister<?>> properties;

    private BoardObject(String objectId, ObjectType type, VersionStamp creationVersion,
                        Map<ObjectProperty<?>, LwwRegister<?>> properties) {
        this.objectId = objectId;
        this.type = type;
        this.creationVersion = creationVersion;
        this.properties = Collections.unmodifiableMap(properties);
    }

    static BoardObject fromDelta(ObjectDelta delta) {
        VersionStamp created = delta.getKind() == ObjectDelta.Kind.CREATE_OBJECT ? delta.getVersion() : null;
        return new BoardObject(delta.getObjectId(), delta.getType(), created, delta.getProperties());
    }

    static BoardObject merge(BoardObject left, BoardObject right) {
        if (left.isCreated() && right.isCreated()
                && (!left.creationVersion.equals(right.creationVersion) || left.type != right.type)) {
            throw new IllegalArgumentException("Conflicting creates for objectId " + left.objectId);
        }
        BoardObject created = left.isCreated() ? left : right;
        Map<ObjectProperty<?>, LwwRegister<?>> merged = new HashMap<>(left.properties);
        right.properties.forEach((key, register) -> merged.merge(key, register, LwwRegister::merge));
        return new BoardObject(left.objectId, created.type, created.creationVersion, merged);
    }

    public String getObjectId() {
        return objectId;
    }

    public boolean isCreated() {
        return creationVersion != null;
    }

    /** 创建操作抵达前返回 null。 */
    public ObjectType getType() {
        return type;
    }

    /** 包含创建者设备 ID。创建操作抵达前返回 null。 */
    public VersionStamp getCreationVersion() {
        return creationVersion;
    }

    public Map<ObjectProperty<?>, LwwRegister<?>> getProperties() {
        return properties;
    }

    /** 属性尚未写入时返回 null。 */
    public <T> T get(ObjectProperty<T> property) {
        LwwRegister<?> register = properties.get(property);
        return register == null ? null : property.read(register.getValue());
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BoardObject)) {
            return false;
        }
        BoardObject object = (BoardObject) other;
        return objectId.equals(object.objectId) && type == object.type
                && Objects.equals(creationVersion, object.creationVersion)
                && properties.equals(object.properties);
    }

    @Override
    public int hashCode() {
        return Objects.hash(objectId, type, creationVersion, properties);
    }
}
