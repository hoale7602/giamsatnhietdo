package vn.iot.thermo;

import jakarta.validation.constraints.*;
import java.util.List;

public final class Dtos {
    private Dtos() {}
    public record UserView(String id, String username, String role, boolean enabled, boolean mustChangePassword, List<String> deviceIds) {}
    public record CreateUser(@NotBlank @Pattern(regexp = "[a-zA-Z0-9_-]{3,32}") String username,
                             @NotBlank @Size(min = 12, max = 72) String password) {}
    public record ChangePassword(@NotBlank String currentPassword, @NotBlank @Size(min = 12, max = 72) String newPassword) {}
    public record ResetPassword(@NotBlank @Size(min = 12, max = 72) String password) {}
    public record UserEnabled(boolean enabled) {}
    public record Grants(@NotNull @Size(max = 100) List<@NotBlank String> deviceIds) {}
    public record PairingView(String code, long expiresAt) {}
    public record Registration(@NotBlank @Size(max = 32) String pairingCode,
        @NotBlank @Pattern(regexp = "[a-fA-F0-9-]{36}") String installationId,
        @NotBlank @Pattern(regexp = "[a-fA-F0-9]{64}") String deviceSecret,
        @NotBlank @Pattern(regexp = "([a-fA-F0-9]{2}:){5}[a-fA-F0-9]{2}") String mac,
        @NotBlank @Size(max = 48) String chip, @NotBlank @Size(max = 32) String firmwareVersion) {}
    public record RegistrationView(String deviceId, String status) {}
    public record DeviceUpdate(@NotBlank @Size(max = 100) String name, @NotNull @Size(max = 120) String location) {}
    public record DeviceView(String id, String name, String location, String status, String mac, String chip,
        String firmwareVersion, String ipAddress, Integer rssi, Long uptimeSeconds, Long lastSeenAt,
        Long approvedAt, long createdAt, boolean online, int connectionTimeoutSeconds, String connectionState, Integer reportIntervalSeconds, String telemetryTransport, String telemetryNetwork, Long lastSampledAt,
        String dataState, String receptionState, long serverNow, DeviceConnection.Policy connectionPolicy,
        Long receptionInterruptedAt, Long recoveryStartedAt, Long dataAgeMs, Long receptionAgeMs, Long stateChangedAt) {}
    public record Reading(boolean sensorOk, @DecimalMin("-55") @DecimalMax("125") Double temperatureC,
        @Positive long sampledAt, @PositiveOrZero long uptimeSeconds, @Min(-127) @Max(0) int rssi,
        @NotBlank @Size(max = 45) String ipAddress, @NotBlank @Size(max = 32) String firmwareVersion,
        @Pattern(regexp = "[a-fA-F0-9]{32}") String bootId, @Positive @Max(4294967295L) Long sampleSequence,
        @Min(5) @Max(5) Integer reportIntervalSeconds, @Pattern(regexp = "WIFI|ETHERNET") String network) {
        public Reading(boolean sensorOk, Double temperatureC, long sampledAt, long uptimeSeconds, int rssi, String ipAddress,
                       String firmwareVersion, String bootId, Long sampleSequence) {
            this(sensorOk, temperatureC, sampledAt, uptimeSeconds, rssi, ipAddress, firmwareVersion, bootId, sampleSequence, null, null);
        }
        public Reading(boolean sensorOk, Double temperatureC, long sampledAt, long uptimeSeconds, int rssi, String ipAddress, String firmwareVersion) {
            this(sensorOk,temperatureC,sampledAt,uptimeSeconds,rssi,ipAddress,firmwareVersion,null,null);
        }
    }
    public record Measurement(String deviceId, boolean sensorOk, Double temperatureC, long sampledAt, long receivedAt,
                              String sampleId, String bootId, Long sampleSequence) {
        public Measurement(String deviceId, boolean sensorOk, Double temperatureC, long sampledAt, long receivedAt) {
            this(deviceId,sensorOk,temperatureC,sampledAt,receivedAt,null,null,null);
        }
    }
    public static DeviceView device(Device d) {
        return device(d, DeviceConnection.DEFAULT_TIMEOUT_SECONDS);
    }
    public static DeviceView device(Device d, int timeoutSeconds) {
        int timeout = DeviceConnection.timeout(timeoutSeconds);
        long now = System.currentTimeMillis();
        String state = DeviceConnection.state(d, now, timeout);
        String data = DeviceConnection.dataState(d, now);
        Long receptionAge = d.lastSeenAt == null ? null : Math.max(0, now - d.lastSeenAt);
        Long dataAge = receptionAge == null ? null : Math.max(receptionAge, d.lastSampledAt == null ? 0 : now - d.lastSampledAt);
        Long changedAt = null;
        if ("RECOVERING".equals(state)) changedAt = d.recoveryStartedAt;
        else if ("OFFLINE".equals(state)) {
            if (d.receptionInterruptedAt != null) changedAt = d.receptionInterruptedAt;
            else if (d.lastSeenAt != null) changedAt = d.lastSeenAt + timeout * 1000L;
        } else if (dataAge != null) {
            changedAt = now - dataAge + ("AGING".equals(data) ? DeviceConnection.freshness(d.reportIntervalSeconds) : "DELAYED".equals(data) ? DeviceConnection.DELAYED_MS : 0);
        }
        return new DeviceView(d.id, d.name, d.location, d.status, d.mac, d.chip, d.firmwareVersion,
            d.ipAddress, d.rssi, d.uptimeSeconds, d.lastSeenAt, d.approvedAt, d.createdAt,
            "FRESH".equals(data), timeout, state, d.reportIntervalSeconds, d.telemetryTransport, d.telemetryNetwork, d.lastSampledAt,
            data, DeviceConnection.receptionState(d, now, timeout), now, DeviceConnection.policy(d), d.receptionInterruptedAt, d.recoveryStartedAt, dataAge, receptionAge, changedAt);
    }
}
