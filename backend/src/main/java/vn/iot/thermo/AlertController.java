package vn.iot.thermo;

import jakarta.validation.Valid;
import java.time.Clock;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api")
class AlertController {
    private final AlertStore store;
    private final AlertEngine engine;
    private final TelegramDirectory directory;
    private final TelegramWorker telegram;
    private final AccountService accounts;
    private final DeviceRepository devices;
    private final Clock clock;
    AlertController(AlertStore store, AlertEngine engine, TelegramDirectory directory, TelegramWorker telegram, AccountService accounts, DeviceRepository devices, Clock clock) {
        this.store = store; this.engine = engine; this.directory = directory; this.telegram = telegram; this.accounts = accounts; this.devices = devices; this.clock = clock;
    }
    @GetMapping("/devices/{id}/alert-status") AlertDtos.Status status(Authentication auth, @PathVariable String id) {
        accounts.requireView(accounts.current(auth), id); return engine.status(id);
    }
    @GetMapping("/admin/devices/{id}/alert-rule") AlertDtos.Rule rule(@PathVariable String id) {
        if (!devices.existsById(id)) throw ApiException.notFound(); return store.rule(id);
    }
    @PutMapping("/admin/devices/{id}/alert-rule") AlertDtos.Rule saveRule(@PathVariable String id, @Valid @RequestBody AlertDtos.RuleUpdate request) {
        return engine.saveRule(id, request, request.enabled() ? telegram.requireReady().id() : telegram.botId());
    }
    @GetMapping("/admin/telegram/status") AlertDtos.BotStatus bot() { return telegram.status(); }
    @GetMapping("/admin/telegram/recipients") List<AlertDtos.Recipient> recipients() { return store.recipients(); }
    @PostMapping("/admin/telegram/registrations") AlertDtos.Registration code(Authentication auth) { return directory.createCode(accounts.current(auth), telegram.requireReady(), clock.millis()); }
    @PostMapping("/admin/telegram/recipients/{id}/approve") AlertDtos.Recipient approve(@PathVariable String id) { return directory.approve(id, telegram.requireReady().id()); }
    @PatchMapping("/admin/telegram/recipients/{id}") AlertDtos.Recipient recipient(@PathVariable String id, @Valid @RequestBody AlertDtos.RecipientUpdate update) { return directory.update(id, update, telegram.botId()); }
    @PostMapping("/admin/telegram/recipients/{id}/test") Map<String, String> test(@PathVariable String id) { return Map.of("eventId", directory.test(id, telegram.requireReady().id(), clock.millis())); }
    @GetMapping("/admin/alerts") AlertDtos.History history(@RequestParam(required = false) String deviceId, @RequestParam(defaultValue = "0") int page) {
        if (page < 0 || page > 100_000) throw ApiException.badRequest("Trang lịch sử không hợp lệ."); return store.history(deviceId, page);
    }
}
