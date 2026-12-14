package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.event.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Characterizes current behavior for the November API audit, including known gaps. */
@SpringBootTest(properties = {"app.telemetry-store=sql", "app.mqtt.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:api-logic-audit;MODE=MSSQLServer;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc @ActiveProfiles("test") @Import(ApiLogicAuditTest.Config.class)
class ApiLogicAuditTest {
    static class AuditClock extends Clock {
        volatile long now = System.currentTimeMillis();
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return Instant.ofEpochMilli(now); }
    }
    static class NotificationGate {
        volatile CountDownLatch entered, release;
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
        public void accepted(TelemetryService.Accepted event) {
            var waiting = release;
            if (waiting == null) return;
            entered.countDown();
            try { if (!waiting.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("audit gate deadline"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
    @TestConfiguration static class Config {
        @Bean @Primary AuditClock auditClock() { return new AuditClock(); }
        @Bean NotificationGate notificationGate() { return new NotificationGate(); }
    }
    @Autowired TelemetryService telemetry;
    @Autowired DeviceRepository devices;
    @Autowired AuditClock clock;
    @Autowired NotificationGate gate;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("taskScheduler") ThreadPoolTaskScheduler scheduler;
    @Autowired @Qualifier("connectivityScheduler") ThreadPoolTaskScheduler connectivityScheduler;
    String id, secret, boot;

    @BeforeEach void prepare() {
        clock.now = System.currentTimeMillis();
        secret = Secrets.randomHex(32); boot = Secrets.randomHex(16);
        var d = new Device();
        d.installationId = UUID.randomUUID().toString(); d.secretHash = Secrets.hash(secret);
        d.mac = "02:11:22:33:44:99"; d.chip = "ESP32"; d.firmwareVersion = "audit"; d.status = "APPROVED";
        id = devices.saveAndFlush(d).id;
    }
    @AfterEach void release() {
        if (gate.release != null) gate.release.countDown();
        gate.release = null; gate.entered = null;
    }
    Dtos.Reading reading(long at, long sequence) {
        return new Dtos.Reading(true, 29.0, at, 10, -50, "192.168.1.16", "audit", boot, sequence, 5, "WIFI");
    }

    @Test void httpResponseDoesNotRunNotificationsOnTheIngestThread() throws Exception {
        gate.entered = new CountDownLatch(1); gate.release = new CountDownLatch(1);
        byte[] body = json.writeValueAsBytes(reading(clock.millis(), 1));
        try (var worker = Executors.newSingleThreadExecutor()) {
            var response = worker.submit(() -> mvc.perform(post("/api/ingest/temperature")
                .header("X-Device-Id", id).header("Authorization", "Bearer " + secret)
                .contentType("application/json").content(body)).andReturn().getResponse());
            try {
                assertThat(response.get(3, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=? AND completed=1", Integer.class, id)).isEqualTo(1);
                assertThat(telemetry.latest(id)).isNotNull();
                assertThat(gate.entered.getCount()).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_outbox WHERE device_id=? AND completed_at IS NULL", Integer.class, id)).isEqualTo(3);
            } finally { gate.release.countDown(); }
            assertThat(response.get(3, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
        }
    }

    @Test void twentyFiveSecondOldLiveReadingIsDisplayedAsDelayed() {
        var accepted = telemetry.acceptMqtt(id, reading(clock.millis() - 25_000, 1), false);
        var d = devices.findById(id).orElseThrow();
        assertThat(accepted.newlyLive()).isTrue();
        assertThat(clock.millis() - accepted.measurement().sampledAt()).isEqualTo(25_000);
        assertThat(DeviceConnection.state(d, clock.millis(), 60)).isEqualTo("AGING");
    }

    @Test void duplicateAndBackfillDoNotPretendDeviceHasResumedLiveDelivery() {
        var r = reading(clock.millis(), 1);
        var first = telemetry.acceptMqtt(id, r, false).measurement();
        clock.now += 70_000;
        assertThat(telemetry.accept(id, "Bearer " + secret, r)).isEqualTo(first);
        telemetry.acceptMqtt(id, reading(clock.millis() - 300_000, 2), true);
        var d = devices.findById(id).orElseThrow();
        assertThat(d.lastSeenAt).isEqualTo(first.receivedAt());
        assertThat(DeviceConnection.state(d, clock.millis(), 60)).isEqualTo("OFFLINE");
    }

    @Test void delayedLiveBeyondThirtySecondsIsRejectedBeforeCreatingReceipt() {
        assertThatThrownBy(() -> telemetry.acceptMqtt(id, reading(clock.millis() - 30_001, 1), false))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status.value()).isEqualTo(400));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=?", Integer.class, id)).isZero();
    }

    @Test void blockedGeneralSchedulerDoesNotBlockOfflineDetection() throws Exception {
        assertThat(connectivityScheduler).isNotSameAs(scheduler);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        scheduler.schedule(() -> {
            entered.countDown();
            try { release.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, Instant.now());
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            var independent = connectivityScheduler.schedule(() -> {}, Instant.now());
            independent.get(1, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }
}
