package vn.iot.thermo;

import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Separate consumers keep a slow socket from blocking alert evaluation. */
@Component
@ConditionalOnProperty(name = "app.telemetry-outbox.workers-enabled", havingValue = "true", matchIfMissing = true)
class TelemetryOutboxWorker {
    private final TelemetryOutbox outbox;
    private final AlertEngine alerts;
    private final ConnectionAlertEngine connectivity;
    private final TelemetryHub hub;
    private final Clock clock;
    TelemetryOutboxWorker(TelemetryOutbox outbox, AlertEngine alerts, ConnectionAlertEngine connectivity, TelemetryHub hub, Clock clock) {
        this.outbox = outbox; this.alerts = alerts; this.connectivity = connectivity; this.hub = hub; this.clock = clock;
    }

    @Scheduled(fixedDelay = 100, scheduler = "telemetryOutboxScheduler")
    public void alerts() { drain("alerts"); }
    @Scheduled(fixedDelay = 100, scheduler = "telemetryOutboxScheduler")
    public void connectivity() { drain("connectivity"); }
    @Scheduled(fixedDelay = 100, scheduler = "telemetryOutboxScheduler")
    public void websocket() { drain("websocket"); }

    void drain(String consumer) {
        for (int i = 0; i < 16; ++i) {
            var delivery = outbox.claim(consumer);
            if (delivery == null) return;
            try {
                switch (consumer) {
                    case "alerts" -> alerts.accept(delivery.measurement());
                    case "connectivity" -> connectivity.evaluate(delivery.deviceId(), false);
                    case "websocket" -> hub.measurement(new TelemetryService.Accepted(delivery.measurement()));
                    default -> throw new IllegalArgumentException("Unknown telemetry consumer");
                }
                outbox.complete(delivery);
            } catch (RuntimeException error) { outbox.failed(delivery, error); }
        }
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000, scheduler = "maintenanceScheduler")
    public void health() {
        Long oldest = outbox.oldestPendingAt();
        if (oldest != null && clock.millis() - oldest > 10_000)
            LoggerFactory.getLogger(getClass()).warn("Telemetry notification backlog; pending={} oldestMs={}", outbox.pending(), clock.millis() - oldest);
        outbox.pruneCompleted();
    }
}
