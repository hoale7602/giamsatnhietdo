package vn.iot.thermo;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DeviceService {
    private final DeviceRepository devices;
    private final PairingRepository pairing;
    private final AccountService accounts;
    private final ConnectionAlertStore connections;
    public DeviceService(DeviceRepository devices, PairingRepository pairing, AccountService accounts, ConnectionAlertStore connections) {
        this.devices = devices; this.pairing = pairing; this.accounts = accounts; this.connections = connections;
    }
    @Transactional
    public Dtos.PairingView createCode(UserAccount admin) {
        String raw = Secrets.randomHex(8).toUpperCase(Locale.ROOT);
        PairingCode code = new PairingCode(); code.hash = Secrets.hash(raw); code.createdBy = admin.id;
        code.expiresAt = System.currentTimeMillis() + 600_000; pairing.save(code);
        return new Dtos.PairingView(raw, code.expiresAt);
    }
    @Transactional
    public Dtos.RegistrationView register(Dtos.Registration request) {
        var existing = devices.findByInstallationId(request.installationId());
        if (existing.isPresent()) {
            Device d = existing.get();
            if (!Secrets.matches(request.deviceSecret(), d.secretHash)) throw ApiException.unauthorized();
            return new Dtos.RegistrationView(d.id, d.status);
        }
        PairingCode code = pairing.lockByHash(Secrets.hash(request.pairingCode().trim().toUpperCase(Locale.ROOT))).orElseThrow(ApiException::unauthorized);
        if (code.expiresAt <= System.currentTimeMillis() || code.usedDeviceId != null) throw ApiException.unauthorized();
        Device d = new Device(); d.installationId = request.installationId(); d.secretHash = Secrets.hash(request.deviceSecret());
        d.mac = request.mac().toUpperCase(Locale.ROOT); d.chip = request.chip(); d.firmwareVersion = request.firmwareVersion();
        d.name = "ESP32 " + d.mac.substring(12).replace(":", "");
        devices.saveAndFlush(d); code.usedDeviceId = d.id; pairing.save(code);
        return new Dtos.RegistrationView(d.id, d.status);
    }
    public Device authenticate(String id, String authorization, boolean requireApproved) {
        if (id == null || authorization == null || !authorization.startsWith("Bearer ")) throw ApiException.unauthorized();
        Device d = devices.findById(id).orElseThrow(ApiException::unauthorized);
        if (!Secrets.matches(authorization.substring(7), d.secretHash)) throw ApiException.unauthorized();
        if ("REVOKED".equals(d.status) || (requireApproved && !"APPROVED".equals(d.status))) throw ApiException.forbidden();
        return d;
    }
    public List<Dtos.DeviceView> visible(UserAccount user) {
        var timeouts = connections.timeouts();
        return devices.findAll().stream().filter(d -> accounts.canView(user, d.id))
            .sorted(Comparator.comparing(d -> d.name)).map(d -> Dtos.device(d, timeouts.getOrDefault(d.id, DeviceConnection.DEFAULT_TIMEOUT_SECONDS))).toList();
    }
    public Dtos.DeviceView view(Device device) { return Dtos.device(device, connections.settings(device.id).timeoutSeconds()); }
    @Transactional
    public Dtos.DeviceView update(String id, Dtos.DeviceUpdate request, UserAccount admin, boolean approve) {
        Device d = devices.findById(id).orElseThrow(ApiException::notFound);
        if (approve && !"PENDING".equals(d.status)) throw ApiException.badRequest("Thiết bị không ở trạng thái chờ duyệt.");
        d.name = request.name().trim(); d.location = request.location().trim();
        if (approve) { d.status = "APPROVED"; d.approvedAt = System.currentTimeMillis(); d.approvedBy = admin.id; }
        return view(devices.save(d));
    }
    @Transactional
    public void revoke(String id) {
        Device d = devices.findById(id).orElseThrow(ApiException::notFound); d.status = "REVOKED"; devices.save(d);
    }
}
