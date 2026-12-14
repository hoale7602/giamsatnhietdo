package vn.iot.thermo;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

/** Explicit opt-in against an isolated SQL Server database, never the production URL. */
@SpringBootTest(properties = {"app.telemetry-store=sql", "app.mqtt.enabled=false", "app.telegram.enabled=false",
    "app.telegram.workers-enabled=false", "app.telemetry-outbox.workers-enabled=false",
    "app.telemetry-outbox.max-pending-per-device=6", "app.admin-password=IsolatedSqlTestOnly!2026"})
@ActiveProfiles("windows")
@EnabledIfEnvironmentVariable(named = "THERMOLINK_SQL_TEST_URL", matches = ".*databaseName=TemperatureMonitorFixTest20261121;.*")
class SqlServerOutboxIT {
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("THERMOLINK_SQL_TEST_URL"));
    }
    @Autowired TelemetryService telemetry;
    @Autowired TelemetryOutbox outbox;
    @Autowired DeviceRepository devices;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;

    @BeforeEach void isolatedDatabaseOnly() {
        assertThat(jdbc.queryForObject("SELECT DB_NAME()", String.class)).isEqualTo("TemperatureMonitorFixTest20261121");
        jdbc.update("DELETE FROM telemetry_outbox");
    }

    @Test void aLockedDeviceTimesOutInsteadOfHoldingIngestIndefinitely() throws Exception {
        var device = new Device(); device.installationId = UUID.randomUUID().toString();
        device.secretHash = Secrets.hash(Secrets.randomHex(32)); device.mac = "02:11:22:33:44:77";
        device.chip = "ESP32"; device.status = "APPROVED"; device.firmwareVersion = "sql-lock-test";
        String id = devices.saveAndFlush(device).id;
        var reading = new Dtos.Reading(true, 29.0, clock.millis(), 1, -50, "192.168.1.16", "sql-test", Secrets.randomHex(16), 1L, 5, "WIFI");
        try (var blocker = jdbc.getDataSource().getConnection(); var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("UPDATE devices SET location='lock smoke' WHERE id=?")) {
                lock.setString(1, id);
                assertThat(lock.executeUpdate()).isEqualTo(1);
            }
            try (var count = blocker.createStatement(); var rows = count.executeQuery("SELECT @@TRANCOUNT")) {
                assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isGreaterThan(0);
            }
            long started = System.nanoTime();
            var request = executor.submit(() -> {
                assertThatThrownBy(() -> telemetry.acceptMqtt(id, reading, false)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            });
            try {
                request.get(12, TimeUnit.SECONDS);
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(10_000);
            } finally { blocker.rollback(); }
            assertThat(telemetry.latest(id)).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=?", Integer.class, id)).isZero();
        }
    }

    @Test void sqlServerMigrationCommitRollbackAndLeases() {
        var device = new Device(); device.installationId = UUID.randomUUID().toString();
        device.secretHash = Secrets.hash(Secrets.randomHex(32)); device.mac = "02:11:22:33:44:66";
        device.chip = "ESP32"; device.status = "APPROVED"; device.firmwareVersion = "sql-test";
        String id = devices.saveAndFlush(device).id, boot = Secrets.randomHex(16);
        long now = clock.millis();
        var first = new Dtos.Reading(true, 29.0, now, 1, -50, "192.168.1.16", "sql-test", boot, 1L, 5, "WIFI");
        telemetry.acceptMqtt(id, first, false);
        telemetry.acceptMqtt(id, first, false);
        var second = new Dtos.Reading(true, 29.1, now + 1, 1, -50, "192.168.1.16", "sql-test", boot, 2L, 5, "WIFI");
        telemetry.acceptMqtt(id, second, false);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_outbox WHERE device_id=?", Integer.class, id)).isEqualTo(6);
        var third = new Dtos.Reading(true, 29.2, now + 2, 1, -50, "192.168.1.16", "sql-test", boot, 3L, 5, "WIFI");
        assertThatThrownBy(() -> telemetry.acceptMqtt(id, third, false)).isInstanceOf(ApiException.class);
        assertThat(telemetry.latest(id).sampleSequence()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=?", Integer.class, id)).isEqualTo(2);
        var firstEvent = outbox.claim("websocket");
        assertThat(firstEvent.measurement().sampleSequence()).isEqualTo(1);
        assertThat(outbox.claim("websocket")).isNull();
        jdbc.update("UPDATE telemetry_outbox SET lease_until=0 WHERE id=?", firstEvent.id());
        var reclaimed = outbox.claim("websocket");
        assertThat(reclaimed.id()).isEqualTo(firstEvent.id());
        outbox.complete(firstEvent); // The abandoned lease must not mark the new owner complete.
        assertThat(outbox.claim("websocket")).isNull();
        outbox.complete(reclaimed);
        var secondEvent = outbox.claim("websocket");
        assertThat(secondEvent.measurement().sampleSequence()).isEqualTo(2);
        outbox.complete(secondEvent);
    }

    @Test void pendingStatisticsDoNotNeedLockedPayloadRows() throws Exception {
        var device = new Device(); device.installationId = UUID.randomUUID().toString();
        device.secretHash = Secrets.hash(Secrets.randomHex(32)); device.mac = "02:11:22:33:44:88";
        device.chip = "ESP32"; device.status = "APPROVED"; device.firmwareVersion = "sql-stats-test";
        String id = devices.saveAndFlush(device).id;
        var reading = new Dtos.Reading(true, 29.0, clock.millis(), 1, -50, "192.168.1.16", "sql-test", Secrets.randomHex(16), 1L, 5, "WIFI");
        telemetry.acceptMqtt(id, reading, false);
        // A real write lock on the clustered payload row reproduces the lookup
        // side of the production deadlock without racing two timed statements.
        try (var blocker = jdbc.getDataSource().getConnection(); var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("UPDATE telemetry_outbox SET payload=payload+' ' WHERE device_id=?")) {
                lock.setString(1, id); assertThat(lock.executeUpdate()).isEqualTo(3);
            }
            try {
                var statistics = executor.submit(() -> jdbc.queryForList("SELECT consumer,COUNT(*) AS pending,MIN(created_at) AS oldest_pending_at FROM telemetry_outbox WHERE completed_at IS NULL GROUP BY consumer"));
                assertThat(statistics.get(3, TimeUnit.SECONDS)).hasSize(3);
            } finally { blocker.rollback(); }
        }
    }
}
