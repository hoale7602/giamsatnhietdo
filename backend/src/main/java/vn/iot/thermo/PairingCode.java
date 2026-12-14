package vn.iot.thermo;

import jakarta.persistence.*;

@Entity
@Table(name = "pairing_codes")
public class PairingCode {
    @Id @Column(length = 64) public String hash;
    @Column(nullable = false) public long expiresAt;
    @Column(nullable = false, length = 36) public String createdBy;
    @Column(length = 36) public String usedDeviceId;
}
