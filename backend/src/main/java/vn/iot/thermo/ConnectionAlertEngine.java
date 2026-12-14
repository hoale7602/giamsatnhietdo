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
class ConnectionAlertEngine {
    private final ConnectionAlertStore store;
    private final AlertStore alerts;
    private final DeviceRepository devices;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final long startedAt;
    ConnectionAlertEngine(ConnectionAlertStore store, AlertStore alerts, DeviceRepository devices, Clock clock, PlatformTransactionManager manager) {
        this.store = store; this.alerts = alerts; this.devices = devices; this.clock = clock; startedAt = clock.millis();
        transaction = new TransactionTemplate(manager); transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    synchronized ConnectionAlertDtos.Rule rule(String id) {
        var d = devices.findById(id).orElseThrow(ApiException::notFound); var s = store.settings(id); var e = store.active(id);
        boolean enabled = s.enabled() && "APPROVED".equals(d.status);
        return new ConnectionAlertDtos.Rule(id, s.enabled(), s.timeoutSeconds(), s.revision(), s.recipients(),
            !enabled ? "DISABLED" : e.isPresent() ? (DeviceConnection.recovering(d, clock.millis()) ? "RECOVERING" : "OFFLINE") : d.lastSeenAt == null ? "WAITING" : clock.millis() - d.lastSeenAt < s.timeoutSeconds() * 1000L ? "ONLINE" : "WAITING",
            d.lastSeenAt, e.map(ConnectionAlertStore.Episode::startedAt).orElse(null));
    }
    synchronized ConnectionAlertDtos.Rule save(String id, ConnectionAlertDtos.Update request, Long botId) {
        var d = devices.findById(id).orElseThrow(ApiException::notFound);
        if (request.timeoutSeconds() < 15 || request.timeoutSeconds() > 3600 || request.recipientIds() == null || request.recipientIds().size() > 100)
            throw ApiException.badRequest("Thời gian mất liên lạc phải từ 15 đến 3600 giây.");
        if (request.enabled() && (!"APPROVED".equals(d.status) || botId == null || request.recipientIds().isEmpty()))
            throw ApiException.badRequest("Cần ESP đã duyệt, bot sẵn sàng và ít nhất một người nhận đang hoạt động.");
        for (String idRecipient : new HashSet<>(request.recipientIds())) {
            var r = alerts.recipient(idRecipient);
            if (request.enabled() && (!"ACTIVE".equals(r.status()) || r.botId() != botId))
                throw ApiException.badRequest("Người nhận phải được xác nhận, đang hoạt động và thuộc bot hiện tại.");
        }
        var previous = store.settings(id);
        boolean changed = previous.enabled() != request.enabled() || previous.timeoutSeconds() != request.timeoutSeconds()
            || !new HashSet<>(previous.recipients()).equals(new HashSet<>(request.recipientIds()));
        if (changed || previous.revision() == 0) transaction.executeWithoutResult(tx -> {
            store.active(id).ifPresent(e -> store.close(e, clock.millis(), "CONFIGURATION_CHANGED"));
            store.save(id, request, previous.revision() + 1, clock.millis());
        });
        return rule(id);
    }
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void received(TelemetryService.Accepted event) {
        try { evaluate(event.measurement().deviceId(), false); }
        catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("Could not evaluate connectivity for device {}; will retry.", event.measurement().deviceId()); }
    }
    @Scheduled(initialDelay = 5000, fixedDelay = 2000, scheduler = "connectivityScheduler")
    public synchronized void sweep() {
        for (String id : store.configuredDevices()) {
            try { evaluate(id, true); }
            catch (RuntimeException e) { LoggerFactory.getLogger(getClass()).warn("Could not evaluate connectivity for device {}; will retry.", id); }
        }
    }
    synchronized void evaluate(String id, boolean allowOffline) {
        transaction.executeWithoutResult(tx -> {
            var d = devices.lockById(id).orElse(null); var s = store.settings(id); var active = store.active(id); long now = clock.millis();
            if (d == null || !"APPROVED".equals(d.status) || !s.enabled()) {
                active.ifPresent(e -> store.close(e, now, d == null || !"APPROVED".equals(d.status) ? "DEVICE_REVOKED" : "CONFIGURATION_CHANGED")); return;
            }
            long timeout = s.timeoutSeconds() * 1000L;
            boolean fresh = d.lastSeenAt != null && now - d.lastSeenAt < timeout;
            if (fresh && d.receptionInterruptedAt == null && active.isPresent()) {
                var e = active.get(); var recipients = store.notified(e.id());
                store.close(e, now, "RECONNECTED");
                store.event(e, "RECOVERY", now, message(e, true, now, s.timeoutSeconds()), recipients);
                LoggerFactory.getLogger(getClass()).info("Device {} reconnected; connectivity episode {} closed.", id, e.id());
            } else if ((!fresh || d.receptionInterruptedAt != null) && active.isEmpty() && allowOffline
                && now - startedAt >= timeout && now - Math.max(s.monitoringSince(), d.receptionInterruptedAt != null ? d.receptionInterruptedAt - timeout : d.lastSeenAt == null ? 0 : d.lastSeenAt) >= timeout) {
                Long contactBeforeLoss = d.lastSeenAt;
                if (contactBeforeLoss != null && d.receptionInterruptedAt != null)
                    contactBeforeLoss = d.receptionInterruptedAt - timeout;
                var e = store.open(d, now, s.revision(), contactBeforeLoss);
                DeviceConnection.interrupt(d, d.lastSeenAt == null ? now : d.lastSeenAt + timeout);
                devices.saveAndFlush(d);
                store.event(e, "ALERT", now, message(e, false, now, s.timeoutSeconds()), s.recipients());
                LoggerFactory.getLogger(getClass()).warn("Device {} has no accepted telemetry for {} seconds; connectivity episode {} opened.", id, s.timeoutSeconds(), e.id());
            }
        });
    }
    private static String time(Long value) { return value == null ? "Chưa nhận dữ liệu" : DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh")).format(Instant.ofEpochMilli(value)) + " (UTC+7)"; }
    private static String message(ConnectionAlertStore.Episode e, boolean recovered, long now, int timeout) {
        return "ThermoLink · " + (recovered ? "ESP ĐÃ KẾT NỐI LẠI" : "ESP MẤT LIÊN LẠC")
            + "\nThiết bị: " + e.name() + "\nID: " + e.deviceId() + "\nVị trí: " + (e.location().isBlank() ? "Chưa đặt vị trí" : e.location())
            + "\n" + (recovered ? "Hệ thống đã nhận dữ liệu trở lại. Thời gian từ lúc phát hiện: " + Math.max(0, (now - e.startedAt()) / 1000) + " giây."
                : "Không nhận được dữ liệu trong ít nhất " + timeout + " giây. Kiểm tra nguồn ESP, Wi-Fi và kết nối API.")
            + "\nLiên lạc cuối trước sự cố: " + time(e.lastSeenAt()) + "\nThời gian: " + time(now) + "\nMã đợt: " + e.id();
    }
}
