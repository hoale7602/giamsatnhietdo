package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
    "app.telemetry-store=sql",
    "spring.datasource.url=jdbc:h2:mem:sqltelemetry;MODE=MSSQLServer;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@RecordApplicationEvents
class SqlTelemetryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired DeviceRepository devices;
    @Autowired TelemetryService telemetry;
    @Autowired Clock clock;
    @Autowired ApplicationEvents events;
    @Autowired TelemetryOutbox outbox;

    @Test void clockBootstrapOnlyServesTimeOnTlsAndNeedsNoDeviceSecret() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/ingest/clock"))
            .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/ingest/clock").secure(true))
            .andExpect(status().isOk()).andExpect(jsonPath("$.epochMillis").isNumber())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
    }

    @Test void httpAndMqttShareAcknowledgementAndBackfillDoesNotChangeLatest() throws Exception {
        String secret = Secrets.randomHex(32);
        var device = new Device();
        device.id = UUID.randomUUID().toString();
        device.installationId = UUID.randomUUID().toString();
        device.secretHash = Secrets.hash(secret);
        device.name = "SQL telemetry";
        device.location = "Test";
        device.mac = "02:11:22:33:44:70";
        device.chip = "ESP32";
        device.firmwareVersion = "1.4.0";
        device.status = "APPROVED";
        device.lastSeenAt = clock.millis() - 121_000;
        device.lastSampledAt = device.lastSeenAt;
        device.reportIntervalSeconds = 5;
        devices.saveAndFlush(device);

        long now = clock.millis();
        String boot = Secrets.randomHex(16);
        var live = new Dtos.Reading(true, 27.5, now, 10, -50, "192.168.1.10", "1.4.0", boot, 1L, 5, "WIFI");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", device.id)
            .header("Authorization", "Bearer " + secret).contentType("application/json").content(json.writeValueAsBytes(live)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sampleId").value(boot + "-1"));
        var future = new Dtos.Reading(true, 27.5, now + 3600000, 10, -50, "192.168.1.10", "1.6.0", boot, 55L, 5, "WIFI");
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", device.id)
            .header("Authorization", "Bearer " + secret).contentType("application/json").content(json.writeValueAsBytes(future)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").value("CLOCK_AHEAD"));
        assertThatThrownBy(() -> telemetry.acceptMqtt(device.id, future, false))
            .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.reason).isEqualTo("CLOCK_AHEAD"));
        var original = telemetry.latest(device.id);
        var candidate = devices.findById(device.id).orElseThrow();
        assertThat(candidate.receptionInterruptedAt).isNotNull();
        assertThat(candidate.recoveryStartedAt).isEqualTo(original.receivedAt());
        var duplicate = telemetry.acceptMqtt(device.id, live, false);
        assertThat(duplicate.measurement()).isEqualTo(original);
        assertThat(duplicate.newlyLive()).isFalse();

        var later = new Dtos.Reading(true, 25.0, now - 180_000, 0, -50, "192.168.1.10", "1.4.0", boot, 3L);
        var earlier = new Dtos.Reading(true, 24.0, later.sampledAt() - later.sampledAt() % 60_000, 0, -50,
            "192.168.1.10", "1.4.0", boot, 2L);
        assertThat(telemetry.acceptMqtt(device.id, later, true).newlyLive()).isFalse();
        mvc.perform(post("/api/ingest/temperature/backfill").header("X-Device-Id", device.id)
            .header("Authorization", "Bearer " + secret).contentType("application/json").content(json.writeValueAsBytes(earlier)))
            .andExpect(status().isOk());
        assertThat(telemetry.latest(device.id)).isEqualTo(original);
        assertThat(telemetry.history(device.id, "1h")).extracting(Dtos.Measurement::temperatureC).containsExactly(24.0, 27.5);
        var stored = devices.findById(device.id).orElseThrow();
        assertThat(stored.lastSeenAt).isEqualTo(original.receivedAt());
        assertThat(stored.reportIntervalSeconds).isEqualTo(5);
        assertThat(stored.receptionInterruptedAt).isEqualTo(candidate.receptionInterruptedAt);
        assertThat(stored.recoveryStartedAt).isEqualTo(candidate.recoveryStartedAt);
        assertThat(stored.recoverySampleId).isEqualTo(original.sampleId());

        // The ESP can lose the MQTT application ACK and retry the same sample over HTTP.
        var mqttFirst = new Dtos.Reading(true, 28.0, now + 1, 11, -50, "192.168.1.10", "1.4.5", boot, 4L, 5, "WIFI");
        var mqttCommit = telemetry.acceptMqtt(device.id, mqttFirst, false);
        var mqttReceipt = mqttCommit.measurement();
        assertThat(mqttCommit.newlyLive()).isTrue();
        assertThat(telemetry.latest(device.id)).isEqualTo(mqttReceipt);
        assertThat(events.stream(TelemetryService.Accepted.class)).isEmpty();
        var firstNotification = outbox.claim("websocket");
        assertThat(firstNotification.measurement()).isEqualTo(original);
        outbox.complete(firstNotification);
        var secondNotification = outbox.claim("websocket");
        assertThat(secondNotification.measurement()).isEqualTo(mqttReceipt);
        outbox.complete(secondNotification);
        mvc.perform(post("/api/ingest/temperature").header("X-Device-Id", device.id)
            .header("Authorization", "Bearer " + secret).contentType("application/json").content(json.writeValueAsBytes(mqttFirst)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sampleId").value(mqttReceipt.sampleId()))
            .andExpect(jsonPath("$.receivedAt").value(mqttReceipt.receivedAt()));
        assertThat(telemetry.latest(device.id)).isEqualTo(mqttReceipt);
        stored = devices.findById(device.id).orElseThrow();
        assertThat(stored.telemetryTransport).isEqualTo("MQTT");

        stored.status = "REVOKED";
        devices.saveAndFlush(stored);
        assertThatThrownBy(() -> telemetry.acceptMqtt(device.id, live, false)).isInstanceOf(ApiException.class);
    }
}
