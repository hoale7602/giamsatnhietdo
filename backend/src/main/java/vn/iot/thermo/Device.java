package vn.iot.thermo;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "devices")
public class Device {
    @Id @Column(length = 36) public String id = UUID.randomUUID().toString();
    @Column(nullable = false, unique = true, length = 36) public String installationId;
    @Column(nullable = false, length = 64) public String secretHash;
    @org.hibernate.annotations.Nationalized @Column(nullable = false, length = 100) public String name = "ESP32 mới";
    @org.hibernate.annotations.Nationalized @Column(nullable = false, length = 120) public String location = "";
    @Column(nullable = false, length = 16) public String status = "PENDING";
    @Column(nullable = false, length = 17) public String mac;
    @Column(nullable = false, length = 48) public String chip;
    @Column(nullable = false, length = 32) public String firmwareVersion;
    @Column(length = 45) public String ipAddress;
    public Integer rssi;
    public Long uptimeSeconds;
    public Long lastSeenAt;
    public Long lastSampledAt;
    public Long receptionInterruptedAt;
    public Long recoveryStartedAt;
    public Long recoverySampledAt;
    @Column(length = 64) public String recoverySampleId;
    @Column(length = 64) public String lastSampleId;
    public Long approvedAt;
    @Column(length = 36) public String approvedBy;
    @Column(nullable = false) public long createdAt = System.currentTimeMillis();
    @jakarta.persistence.Column(name = "report_interval_seconds") Integer reportIntervalSeconds;
    @jakarta.persistence.Column(name = "telemetry_transport", length = 8) String telemetryTransport;
    @jakarta.persistence.Column(name = "telemetry_network", length = 8) String telemetryNetwork;
}
