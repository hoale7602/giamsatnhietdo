package vn.iot.thermo;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/devices/{id}/connection-alert")
class ConnectionAlertController {
    private final ConnectionAlertEngine engine;
    private final TelegramWorker telegram;
    ConnectionAlertController(ConnectionAlertEngine engine, TelegramWorker telegram) { this.engine = engine; this.telegram = telegram; }
    @GetMapping ConnectionAlertDtos.Rule rule(@PathVariable String id) { return engine.rule(id); }
    @PutMapping ConnectionAlertDtos.Rule save(@PathVariable String id, @Valid @RequestBody ConnectionAlertDtos.Update value) {
        return engine.save(id, value, value.enabled() ? telegram.requireReady().id() : telegram.botId());
    }
}
