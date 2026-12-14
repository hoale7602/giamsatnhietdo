package vn.iot.thermo;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

interface UserRepository extends JpaRepository<UserAccount, String> {
    Optional<UserAccount> findByUsername(String username);
}
interface DeviceRepository extends JpaRepository<Device, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@jakarta.persistence.QueryHint(name = "jakarta.persistence.query.timeout", value = "5000"))
    @Query("select d from Device d where d.id = :id")
    Optional<Device> lockById(String id);
    Optional<Device> findByInstallationId(String installationId);
    List<Device> findByStatus(String status);
}
interface PairingRepository extends JpaRepository<PairingCode, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PairingCode p where p.hash = :hash")
    Optional<PairingCode> lockByHash(String hash);
}
interface GrantRepository extends JpaRepository<DeviceGrant, DeviceGrant.Key> {
    List<DeviceGrant> findByUserId(String userId);
    boolean existsByUserIdAndDeviceId(String userId, String deviceId);
    void deleteByUserId(String userId);
}
