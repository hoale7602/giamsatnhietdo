package vn.iot.thermo;

import java.time.Clock;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Read-only dashboard snapshot, restricted to the current account's devices. */
@RestController
class MonitoringController {
    record Connection(boolean enabled, int timeoutSeconds, String state, Long offlineSince) {}
    record MonitorDevice(String deviceId, AlertDtos.Status temperature, Connection connection) {}
    record Snapshot(long evaluatedAt, boolean telegramEnabled, boolean telegramReady, List<MonitorDevice> devices) {}
    private final AccountService accounts;
    private final DeviceService devices;
    private final AlertEngine temperatures;
    private final ConnectionAlertEngine connections;
    private final TelegramWorker telegram;
    private final Clock clock;
    MonitoringController(AccountService accounts, DeviceService devices, AlertEngine temperatures, ConnectionAlertEngine connections, TelegramWorker telegram, Clock clock) {
        this.accounts = accounts; this.devices = devices; this.temperatures = temperatures; this.connections = connections; this.telegram = telegram; this.clock = clock;
    }
    @GetMapping("/api/monitoring") Snapshot snapshot(Authentication auth) {
        var visible = devices.visible(accounts.current(auth)).stream().filter(d -> "APPROVED".equals(d.status())).map(d -> {
            var connection = connections.rule(d.id());
            return new MonitorDevice(d.id(), temperatures.status(d.id()), new Connection(connection.enabled(), connection.timeoutSeconds(), connection.state(), connection.offlineSince()));
        }).toList();
        var bot = telegram.status();
        return new Snapshot(clock.millis(), bot.enabled(), bot.ready(), visible);
    }
}
