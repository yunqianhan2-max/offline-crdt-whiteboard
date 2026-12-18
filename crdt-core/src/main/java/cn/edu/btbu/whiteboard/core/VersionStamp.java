package cn.edu.btbu.whiteboard.core;

import java.util.Objects;

/** 先比较逻辑计数，计数相同时按小写设备 UUID 裁决。 */
public final class VersionStamp implements Comparable<VersionStamp> {
    private final long counter;
    private final String deviceId;

    public VersionStamp(long counter, String deviceId) {
        if (counter <= 0) {
            throw new IllegalArgumentException("counter must be positive");
        }
        this.counter = counter;
        this.deviceId = BoardIds.uuid(deviceId, "deviceId");
    }

    public long getCounter() {
        return counter;
    }

    public String getDeviceId() {
        return deviceId;
    }

    @Override
    public int compareTo(VersionStamp other) {
        int comparison = Long.compare(counter, other.counter);
        return comparison != 0 ? comparison : deviceId.compareTo(other.deviceId);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof VersionStamp)) {
            return false;
        }
        VersionStamp stamp = (VersionStamp) other;
        return counter == stamp.counter && deviceId.equals(stamp.deviceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(counter, deviceId);
    }
}
