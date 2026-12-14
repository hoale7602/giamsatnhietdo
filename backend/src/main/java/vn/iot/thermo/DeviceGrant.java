package vn.iot.thermo;

import jakarta.persistence.*;
import java.io.Serializable;
import java.util.Objects;

@Entity @Table(name = "device_grants") @IdClass(DeviceGrant.Key.class)
public class DeviceGrant {
    @Id @Column(length = 36) public String userId;
    @Id @Column(length = 36) public String deviceId;
    public DeviceGrant() {}
    public DeviceGrant(String userId, String deviceId) { this.userId = userId; this.deviceId = deviceId; }
    public static class Key implements Serializable {
        public String userId;
        public String deviceId;
        public Key() {}
        @Override public boolean equals(Object other) { return other instanceof Key k && Objects.equals(userId, k.userId) && Objects.equals(deviceId, k.deviceId); }
        @Override public int hashCode() { return Objects.hash(userId, deviceId); }
    }
}
