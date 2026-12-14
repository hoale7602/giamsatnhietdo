package vn.iot.thermo;

import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api")
public class ApiController {
    private final AccountService accounts;
    private final DeviceService devices;
    private final DeviceRepository repository;
    private final TelemetryService telemetry;
    private final SessionRevoker sessions;
    public ApiController(AccountService accounts, DeviceService devices, DeviceRepository repository, TelemetryService telemetry, SessionRevoker sessions) {
        this.accounts = accounts; this.devices = devices; this.repository = repository; this.telemetry = telemetry; this.sessions = sessions;
    }
    @GetMapping("/csrf") public Map<String, String> csrf(CsrfToken token) { return Map.of("token", token.getToken()); }
    @GetMapping("/auth/me") public Dtos.UserView me(Authentication auth) { return accounts.view(accounts.current(auth)); }
    @PostMapping("/auth/password") public void password(Authentication auth, @Valid @RequestBody Dtos.ChangePassword request) {
        UserAccount user = accounts.current(auth); accounts.changePassword(user, request); sessions.revoke(user.username);
    }
    @GetMapping("/devices") public List<Dtos.DeviceView> devices(Authentication auth) { return devices.visible(accounts.current(auth)); }
    @GetMapping("/devices/{id}") public Dtos.DeviceView device(Authentication auth, @PathVariable String id) {
        accounts.requireView(accounts.current(auth), id); return devices.view(repository.findById(id).orElseThrow(ApiException::notFound));
    }
    @GetMapping("/devices/{id}/latest") public Dtos.Measurement latest(Authentication auth, @PathVariable String id) {
        accounts.requireView(accounts.current(auth), id); return telemetry.latest(id);
    }
    @GetMapping("/devices/{id}/history") public List<Dtos.Measurement> history(Authentication auth, @PathVariable String id, @RequestParam(defaultValue = "24h") String range) {
        accounts.requireView(accounts.current(auth), id); return telemetry.history(id, range);
    }
}

@RestController @RequestMapping("/api/admin")
class AdminController {
    private final AccountService accounts;
    private final UserRepository users;
    private final DeviceService devices;
    private final SessionRevoker sessions;
    private final MqttCredentials mqttCredentials;
    AdminController(AccountService accounts, UserRepository users, DeviceService devices, SessionRevoker sessions, MqttCredentials mqttCredentials) {
        this.accounts = accounts; this.users = users; this.devices = devices; this.sessions = sessions;
        this.mqttCredentials = mqttCredentials;
    }
    @GetMapping("/users") public List<Dtos.UserView> users() { return users.findAll().stream().sorted(Comparator.comparing(u -> u.username)).map(accounts::view).toList(); }
    @PostMapping("/users") public Dtos.UserView create(@Valid @RequestBody Dtos.CreateUser request) { return accounts.create(request); }
    @PatchMapping("/users/{id}/enabled") public void enabled(@PathVariable String id, @RequestBody Dtos.UserEnabled request) {
        accounts.enabled(id, request.enabled()); if (!request.enabled()) sessions.revoke(users.findById(id).orElseThrow(ApiException::notFound).username);
    }
    @PostMapping("/users/{id}/password") public void reset(@PathVariable String id, @Valid @RequestBody Dtos.ResetPassword request) {
        accounts.reset(id, request.password()); sessions.revoke(users.findById(id).orElseThrow(ApiException::notFound).username);
    }
    @PutMapping("/users/{id}/devices") public void grants(@PathVariable String id, @Valid @RequestBody Dtos.Grants request) { accounts.assign(id, request.deviceIds()); }
    @PostMapping("/pairing-codes") public Dtos.PairingView code(Authentication auth) { return devices.createCode(accounts.current(auth)); }
    @PostMapping("/devices/{id}/approve") public Dtos.DeviceView approve(Authentication auth, @PathVariable String id, @Valid @RequestBody Dtos.DeviceUpdate request) {
        return devices.update(id, request, accounts.current(auth), true);
    }
    @PatchMapping("/devices/{id}") public Dtos.DeviceView update(Authentication auth, @PathVariable String id, @Valid @RequestBody Dtos.DeviceUpdate request) {
        return devices.update(id, request, accounts.current(auth), false);
    }
    @PostMapping("/devices/{id}/mqtt-credentials")
    public ResponseEntity<MqttCredentials.Issued> issueMqttCredentials(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mqttCredentials.issue(id));
    }
    @PostMapping("/devices/{id}/revoke") public void revoke(@PathVariable String id) { devices.revoke(id); }
}

@RestController @RequestMapping("/api/ingest")
class IngestController {
    private final DeviceService devices;
    private final TelemetryService telemetry;
    IngestController(DeviceService devices, TelemetryService telemetry) { this.devices = devices; this.telemetry = telemetry; }
    @PostMapping("/registrations") public Dtos.RegistrationView register(@Valid @RequestBody Dtos.Registration request) { return devices.register(request); }
    @GetMapping("/status") public Dtos.RegistrationView status(@RequestHeader(value = "X-Device-Id", required = false) String id,
        @RequestHeader(value = "Authorization", required = false) String authorization) {
        Device d = devices.authenticate(id, authorization, false); return new Dtos.RegistrationView(d.id, d.status);
    }
    // The device has no reliable wall clock at cold boot. No device credential
    // is needed for this one TLS-only, non-cacheable public time response.
    @GetMapping("/clock")
    public ResponseEntity<Map<String, Long>> clock(jakarta.servlet.http.HttpServletRequest request) {
        if (!request.isSecure()) throw ApiException.forbidden();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("epochMillis", System.currentTimeMillis()));
    }
    @GetMapping("/time")
    public Map<String, Long> time(@RequestHeader(value = "X-Device-Id", required = false) String id,
        @RequestHeader(value = "Authorization", required = false) String authorization) {
        devices.authenticate(id, authorization, false);
        return Map.of("epochMillis", System.currentTimeMillis());
    }
    @PostMapping("/temperature") public Dtos.Measurement temperature(@RequestHeader(value = "X-Device-Id", required = false) String id,
        @RequestHeader(value = "Authorization", required = false) String authorization, @Valid @RequestBody Dtos.Reading reading) {
        return telemetry.accept(id, authorization, reading);
    }
    @PostMapping("/temperature/backfill")
    public Dtos.Measurement history(@RequestHeader(value = "X-Device-Id", required = false) String id,
        @RequestHeader(value = "Authorization", required = false) String authorization, @Valid @RequestBody Dtos.Reading reading) {
        return telemetry.accept(id, authorization, reading, true);
    }
}
