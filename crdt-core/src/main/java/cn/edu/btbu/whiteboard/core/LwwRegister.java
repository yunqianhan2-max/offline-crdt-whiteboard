package cn.edu.btbu.whiteboard.core;

import java.util.Objects;

/** 带逻辑版本的不可变属性。合法重传必须保留原版本和原值。 */
public final class LwwRegister<T> {
    private final VersionStamp version;
    private final T value;

    LwwRegister(VersionStamp version, T value) {
        this.version = Objects.requireNonNull(version, "version");
        this.value = Objects.requireNonNull(value, "value");
    }

    public VersionStamp getVersion() {
        return version;
    }

    public T getValue() {
        return value;
    }

    LwwRegister<?> merge(LwwRegister<?> other) {
        int comparison = version.compareTo(other.version);
        if (comparison == 0 && !value.equals(other.value)) {
            throw new IllegalArgumentException("Conflicting values for the same property version");
        }
        return comparison >= 0 ? this : other;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof LwwRegister)) {
            return false;
        }
        LwwRegister<?> register = (LwwRegister<?>) other;
        return version.equals(register.version) && value.equals(register.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, value);
    }
}
