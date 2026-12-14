package vn.iot.thermo;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.event.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AlertEngine {
    private final AlertStore store;
    private final DeviceRepository devices;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final Map<String, AlertWindow> windows = new HashMap<>();
    AlertEngine(AlertStore store, DeviceRepository devices, Clock clock, PlatformTransactionManager manager) {
        this.store = store; this.devices = devices; this.clock = clock;
        transaction = new TransactionTemplate(manager); transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void received(TelemetryService.Accepted event) {
        try { accept(event.measurement()); }
        catch (RuntimeException e) {
            // Accepted telemetry and WebSocket delivery must survive an alert subsystem failure.
            LoggerFactory.getLogger(getClass()).error("Alert evaluation failed for device {}. Will retry on the next measurement.", event.measurement().deviceId());
        }
    }
    synchronized void accept(Dtos.Measurement measurement) {
        var rule = store.rule(measurement.deviceId());
        var device = devices.findById(measurement.deviceId()).orElse(null);
        if (!rule.enabled() || device == null || !"APPROVED".equals(device.status)) { windows.remove(measurement.deviceId()); return; }
        AlertWindow window = windows.compute(measurement.deviceId(), (id, previous) -> previous == null || previous.revision != rule.revision() ? new AlertWindow(rule.revision(), rule.windowMinutes()) : previous);
        window.accept(measurement, device.reportIntervalSeconds);
        window.expire(clock.millis());
        if (!window.ready()) return;
        double average = window.average(); long now = clock.millis();
        transaction.executeWithoutResult(tx -> {
            var active = store.active(device.id);
            if (active.isEmpty() && average > rule.thresholdC()) {
                var episode = store.open(device, rule, now);
                store.event(episode.id() + ":ALERT", episode, "ALERT", now, average, message(episode, "ALERT", average, now), rule.recipientIds());
            } else if (active.isPresent()) {
                var episode = active.get();
                if (average <= rule.recoveryThresholdC()) {
                    var recipients = store.episodeRecipients(episode.id());
                    store.close(episode, now, "RECOVERED");
                    store.event(episode.id() + ":RECOVERY", episode, "RECOVERY", now, average, message(episode, "RECOVERY", average, now), recipients);
                } else if (episode.nextReminderAt() != null && now >= episode.nextReminderAt()) {
                    store.event(episode.id() + ":REMINDER:" + episode.nextReminderAt(), episode, "REMINDER", now, average, message(episode, "REMINDER", average, now), rule.recipientIds());
                    store.postponeReminder(device.id, now + 900_000);
                }
            }
        });
    }
    synchronized AlertDtos.Rule saveRule(String id, AlertDtos.RuleUpdate request, Long botId) {
        var device = devices.findById(id).orElseThrow(ApiException::notFound);
        if (request.thresholdC() == null || !Double.isFinite(request.thresholdC()) || request.thresholdC() < -55 || request.thresholdC() > 125 || request.windowMinutes() < 1 || request.windowMinutes() > 60)
            throw ApiException.badRequest("Ngưỡng phải từ -55 đến 125°C và khoảng trung bình từ 1 đến 60 phút.");
        if (request.enabled() && (!"APPROVED".equals(device.status) || botId == null || request.recipientIds().isEmpty()))
            throw ApiException.badRequest("Cần ESP đã duyệt, bot sẵn sàng và ít nhất một người nhận đang hoạt động.");
        for (String recipientId : new HashSet<>(request.recipientIds())) {
            var recipient = store.recipient(recipientId);
            if (request.enabled() && (!"ACTIVE".equals(recipient.status()) || recipient.botId() != botId))
                throw ApiException.badRequest("Danh sách có người nhận chưa được duyệt, đã tắt hoặc thuộc bot cũ.");
        }
        var previous = store.rule(id);
        boolean reset = previous.enabled() != request.enabled() || previous.thresholdC() != request.thresholdC() || previous.windowMinutes() != request.windowMinutes();
        transaction.executeWithoutResult(tx -> {
            if (reset) store.active(id).ifPresent(episode -> store.close(episode, clock.millis(), "CONFIGURATION_CHANGED"));
            store.saveRule(id, request, previous.revision() + (reset || previous.revision() == 0 ? 1 : 0));
        });
        if (reset) windows.remove(id);
        return store.rule(id);
    }
    synchronized AlertDtos.Status status(String id) {
        var device = devices.findById(id).orElseThrow(ApiException::notFound);
        var rule = store.rule(id); var window = windows.get(id);
        if (window != null && window.revision != rule.revision()) { windows.remove(id); window = null; }
        if (window != null) window.expire(clock.millis());
        boolean enabled = rule.enabled() && "APPROVED".equals(device.status);
        String data = !enabled ? "DISABLED" : window == null || window.noData() ? "NO_DATA" : window.ready() ? "READY" : "WARMING_UP";
        return new AlertDtos.Status(id, enabled, data, store.active(id).isPresent() ? "ACTIVE" : "NORMAL", window == null ? null : window.average(), rule.windowMinutes(),
            rule.thresholdC(), rule.recoveryThresholdC(), window == null ? null : window.evaluatedAt(), window == null ? 0 : window.size(), window == null ? 0 : window.collectedSeconds());
    }
    synchronized boolean readyToSend(String deviceId) { return "READY".equals(status(deviceId).dataStatus()); }
    @Scheduled(fixedDelay = 2000)
    public synchronized void sweep() {
        windows.values().forEach(w -> w.expire(clock.millis()));
        for (String id : store.configuredDevices()) {
            var device = devices.findById(id).orElse(null);
            if (device == null || !"APPROVED".equals(device.status)) {
                windows.remove(id);
                transaction.executeWithoutResult(tx -> store.active(id).ifPresent(e -> store.close(e, clock.millis(), "DEVICE_REVOKED")));
            }
        }
    }
    private static String message(AlertStore.Episode e, String kind, double average, long now) {
        String heading = switch (kind) { case "RECOVERY" -> "ĐÃ PHỤC HỒI"; case "REMINDER" -> "NHẮC LẠI BÁO ĐỘNG"; default -> "BÁO ĐỘNG NHIỆT ĐỘ"; };
        String time = DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(Instant.ofEpochMilli(now));
        return String.format(Locale.ROOT, "ThermoLink · %s\nThiết bị: %s\nVị trí: %s\nTrung bình %d phút: %.2f°C\nNgưỡng: >%.2f°C · Phục hồi: ≤%.2f°C\nThời gian: %s (UTC+7)\nMã đợt: %s",
            heading, e.name(), e.location().isBlank() ? "Chưa đặt vị trí" : e.location(), e.minutes(), average, e.threshold(), e.threshold() - .5, time, e.id());
    }
}
