package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;

/** The insert belongs to the measurement transaction; delivery never holds it open. */
@Component
class TelemetryOutbox {
    static final List<String> CONSUMERS = List.of("alerts", "connectivity", "websocket");
    static final long LEASE_MS = 300_000;
    record Delivery(String id, String token, String deviceId, Dtos.Measurement measurement, int attempts) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final int maxPendingPerDevice;

    TelemetryOutbox(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                    @Value("${app.telemetry-outbox.max-pending-per-device:60000}") int maxPendingPerDevice) {
        this.jdbc = jdbc; this.json = json; this.clock = clock;
        if (maxPendingPerDevice < 3) throw new IllegalArgumentException("Outbox capacity must fit one sample");
        this.maxPendingPerDevice = maxPendingPerDevice;
    }

    void append(Dtos.Measurement measurement) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Outbox requires the measurement transaction");
        // The caller holds the device row lock, so concurrent ingests cannot overrun this cap.
        long pending = jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_outbox WHERE device_id=CAST(? AS varchar(36)) AND completed_at IS NULL", Long.class, measurement.deviceId());
        if (pending > maxPendingPerDevice - CONSUMERS.size())
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Hàng đợi thông báo đã đầy. Thiết bị cần thử lại.");
        String payload;
        try { payload = json.writeValueAsString(measurement); }
        catch (Exception e) { throw new IllegalStateException("Could not encode telemetry event", e); }
        long now = clock.millis();
        for (String consumer : CONSUMERS) {
            jdbc.update("INSERT INTO telemetry_outbox(id,device_id,sample_id,consumer,sampled_at,created_at,payload,available_at) VALUES(?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), measurement.deviceId(), measurement.sampleId(), consumer,
                measurement.sampledAt(), now, payload, now);
        }
    }

    Delivery claim(String consumer) {
        long now = clock.millis();
        // A delayed/leased head blocks only its own device and consumer, not the fleet.
        var ids = jdbc.queryForList("SELECT TOP (8) o.id FROM telemetry_outbox o WHERE o.consumer=? AND o.completed_at IS NULL "
            + "AND o.available_at<=? AND o.lease_until<=? AND NOT EXISTS (SELECT 1 FROM telemetry_outbox p "
            + "WHERE p.device_id=o.device_id AND p.consumer=o.consumer AND p.completed_at IS NULL AND p.sampled_at<o.sampled_at) "
            + "ORDER BY o.created_at,o.sampled_at,o.id", String.class, consumer, now, now);
        for (String id : ids) {
            String token = UUID.randomUUID().toString();
            if (jdbc.update("UPDATE telemetry_outbox SET lease_until=?,lease_token=?,attempts=attempts+1 "
                + "WHERE id=? AND completed_at IS NULL AND lease_until<=? AND available_at<=?",
                now + LEASE_MS, token, id, now, now) != 1) continue;
            try {
                return jdbc.queryForObject("SELECT device_id,payload,attempts FROM telemetry_outbox WHERE id=? AND lease_token=?",
                    (row, index) -> {
                        try { return new Delivery(id, token, row.getString(1), json.readValue(row.getString(2), Dtos.Measurement.class), row.getInt(3)); }
                        catch (Exception e) { throw new IllegalStateException("Invalid stored telemetry event", e); }
                    }, id, token);
            } catch (RuntimeException e) {
                fail(id, token, 1, e);
            }
        }
        return null;
    }

    void complete(Delivery delivery) {
        jdbc.update("UPDATE telemetry_outbox SET completed_at=?,lease_until=0,lease_token=NULL,last_error=NULL WHERE id=? AND lease_token=?",
            clock.millis(), delivery.id(), delivery.token());
    }

    void failed(Delivery delivery, RuntimeException error) { fail(delivery.id(), delivery.token(), delivery.attempts(), error); }

    private void fail(String id, String token, int attempts, RuntimeException error) {
        long delay = Math.min(60_000, 1000L << Math.min(attempts, 6));
        jdbc.update("UPDATE telemetry_outbox SET available_at=?,lease_until=0,lease_token=NULL,last_error=? WHERE id=? AND lease_token=? AND completed_at IS NULL",
            clock.millis() + delay, error.getClass().getSimpleName().substring(0, Math.min(100, error.getClass().getSimpleName().length())), id, token);
        LoggerFactory.getLogger(getClass()).warn("Telemetry event delayed; id={} attempts={} error={}", id, attempts, error.getClass().getSimpleName());
    }

    long pending() { return jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_outbox WHERE completed_at IS NULL", Long.class); }
    Long oldestPendingAt() { return jdbc.queryForObject("SELECT MIN(created_at) FROM telemetry_outbox WHERE completed_at IS NULL", Long.class); }
    void pruneCompleted() {
        jdbc.update("DELETE FROM telemetry_outbox WHERE id IN (SELECT TOP (2000) id FROM telemetry_outbox WHERE completed_at<? ORDER BY completed_at)",
            clock.millis() - 86_400_000L);
    }
}
