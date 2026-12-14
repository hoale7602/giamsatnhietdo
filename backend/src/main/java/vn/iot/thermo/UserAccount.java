package vn.iot.thermo;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "user_accounts")
public class UserAccount {
    @Id @Column(length = 36) public String id = UUID.randomUUID().toString();
    @Column(nullable = false, unique = true, length = 32) public String username;
    @Column(nullable = false, length = 100) public String passwordHash;
    @Column(nullable = false, length = 16) public String role = "VIEWER";
    @Column(nullable = false) public boolean enabled = true;
    @Column(nullable = false) public boolean mustChangePassword = true;
    @Column(nullable = false) public long createdAt = System.currentTimeMillis();
}
