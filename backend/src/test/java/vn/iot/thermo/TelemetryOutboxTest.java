package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {"app.telemetry-store=sql", "app.telemetry-outbox.max-pending-per-device=6",
    "spring.datasource.url=jdbc:h2:mem:outbox;MODE=MSSQLServer;DB_CLOSE_DELAY=-1"})
@ActiveProfiles("test") @Import(TelemetryOutboxTest.Config.class)
class TelemetryOutboxTest {
    static class MutableClock extends Clock {
        long now = System.currentTimeMillis();
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return Instant.ofEpochMilli(now); }
    }
    @TestConfiguration static class Config { @Bean @Primary MutableClock mutableClock() { return new MutableClock(); } }
    @Autowired TelemetryService telemetry;
    @Autowired TelemetryOutbox outbox;
    @Autowired DeviceRepository devices;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MutableClock clock;
    String id, boot;
    @BeforeEach void prepare() {
        jdbc.update("DELETE FROM telemetry_outbox");
        clock.now = System.currentTimeMillis(); boot = Secrets.randomHex(16);
        var device = new Device(); device.installationId = UUID.randomUUID().toString();
        device.secretHash = Secrets.hash(Secrets.randomHex(32)); device.mac = "02:11:22:33:44:55";
        device.chip = "ESP32"; device.status = "APPROVED"; device.firmwareVersion = "test";
        id = devices.saveAndFlush(device).id;
    }
    TelemetryService.SqlCommit accept(long sequence) {
        return telemetry.acceptMqtt(id, new Dtos.Reading(true, 29.0, clock.millis() + sequence, 1, -50,
            "192.168.1.16", "test", boot, sequence, 5, "WIFI"), false);
    }
    @Test void duplicateDoesNotAppendEventsAndCapacityFailureRollsBackTheSample() {
        accept(1); accept(1); accept(2);
        assertThat(outbox.pending()).isEqualTo(6);
        assertThatThrownBy(() -> accept(3)).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status.value()).isEqualTo(503));
        assertThat(telemetry.latest(id).sampleSequence()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM telemetry_receipts WHERE device_id=?", Integer.class, id)).isEqualTo(2);
    }
    @Test void leasesSurviveStoreRecreationAndAStaleOwnerCannotCompleteAnotherLease() {
        accept(1); accept(2);
        var abandoned = outbox.claim("websocket");
        var restarted = new TelemetryOutbox(jdbc, json, clock, 6);
        assertThat(restarted.claim("websocket")).isNull();
        clock.now += TelemetryOutbox.LEASE_MS + 1;
        var recovered = restarted.claim("websocket");
        assertThat(recovered.id()).isEqualTo(abandoned.id());
        assertThat(recovered.token()).isNotEqualTo(abandoned.token());
        outbox.complete(abandoned);
        assertThat(restarted.claim("websocket")).isNull();
        restarted.complete(recovered);
        assertThat(restarted.claim("websocket").measurement().sampleSequence()).isEqualTo(2);
    }
    @Test void slowWebsocketDoesNotBlockIngestOrTheOtherConsumers() throws Exception {
        accept(1);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var hub = mock(TelemetryHub.class);
        doAnswer(call -> { entered.countDown(); release.await(5, TimeUnit.SECONDS); return null; }).when(hub).measurement(any());
        var worker = new TelemetryOutboxWorker(outbox, mock(AlertEngine.class), mock(ConnectionAlertEngine.class), hub, clock);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = executor.submit(() -> worker.drain("websocket"));
            try {
                assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(accept(2).newlyLive()).isTrue();
                assertThat(outbox.claim("alerts")).isNotNull();
                assertThat(outbox.claim("connectivity")).isNotNull();
            } finally { release.countDown(); }
            waiting.get(3, TimeUnit.SECONDS);
        }
    }
    @Test void failureKeepsTheEventForRetry() {
        accept(1);
        var delivery = outbox.claim("alerts");
        outbox.failed(delivery, new IllegalStateException("test"));
        assertThat(outbox.claim("alerts")).isNull();
        clock.now += 5000;
        assertThat(outbox.claim("alerts").id()).isEqualTo(delivery.id());
    }
}
