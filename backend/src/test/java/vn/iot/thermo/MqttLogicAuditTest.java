package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.eclipse.paho.client.mqttv3.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MqttLogicAuditTest {
    private static final String ID = "11111111-1111-1111-1111-111111111111";
    private static final String TELEMETRY = "thermolink/v1/devices/" + ID + "/telemetry";
    private static final String ACK = "thermolink/v1/devices/" + ID + "/ack";
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest @ValueSource(strings = {"null", "[", "[]", "{}", "{\"requestId\":\"invalid!\"}"})
    void malformedPacketDoesNotPreventTheFollowingValidProbe(String malformed) throws Exception {
        var devices = mock(DeviceRepository.class);
        var client = mock(MqttAsyncClient.class);
        var device = new Device(); device.status = "APPROVED";
        when(devices.findById(ID)).thenReturn(Optional.of(device));
        when(client.isConnected()).thenReturn(true);
        var target = new MqttTelemetry(null, devices, json, null, client);
        try {
            target.receive(TELEMETRY, packet(1, malformed));
            verify(client).messageArrivedComplete(1, 1);
            target.receive(TELEMETRY, probe(2));
            verify(client, timeout(2000)).publish(eq(ACK), any(byte[].class), eq(1), eq(false), eq("2"), any(IMqttActionListener.class));
            verify(client, timeout(2000)).messageArrivedComplete(2, 1);
        } finally { close(target, client); }
    }

    @Test void queueIsBoundedAndPubackWaitsForProcessing() throws Exception {
        var devices = mock(DeviceRepository.class);
        var client = mock(MqttAsyncClient.class);
        var entered = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var device = new Device(); device.status = "APPROVED";
        when(client.isConnected()).thenReturn(true);
        when(devices.findById(ID)).thenAnswer(call -> {
            entered.countDown();
            if (!unblock.await(5, TimeUnit.SECONDS)) throw new AssertionError("Blocked ingest timed out");
            return Optional.of(device);
        });
        var target = new MqttTelemetry(null, devices, json, null, client);
        try {
            target.receive(TELEMETRY, probe(1));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            target.receive(TELEMETRY, probe(1)); // Broker redelivery while the same packet is in flight.
            IntStream.rangeClosed(2, 10).forEach(i -> target.receive(TELEMETRY, probe(i)));
            verify(client, never()).messageArrivedComplete(1, 1);
            verify(client).publish(eq(ACK), eq(json.writeValueAsBytes(new MqttTelemetry.Ack("a", 503, null))), eq(1), eq(false), eq("a"), any(IMqttActionListener.class));
            verify(client).messageArrivedComplete(10, 1);
            // A live packet must reach validation without waiting for a blocked probe.
            target.receive(TELEMETRY, packet(11, "{\"type\":\"live\",\"requestId\":\"b\"}"));
            verify(client, timeout(2000)).publish(eq(ACK), eq(json.writeValueAsBytes(new MqttTelemetry.Ack("b", 400, null))),
                eq(1), eq(false), eq("b"), any(IMqttActionListener.class));
            verify(client, never()).messageArrivedComplete(1, 1);
            unblock.countDown();
            verify(client, timeout(2000)).messageArrivedComplete(1, 1);
        } finally { unblock.countDown(); close(target, client); }
    }

    private static MqttMessage probe(int id) {
        return packet(id, "{\"type\":\"probe\",\"requestId\":\"" + Integer.toHexString(id) + "\"}");
    }

    private static MqttMessage packet(int id, String payload) {
        var packet = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
        packet.setId(id);
        packet.setQos(1);
        return packet;
    }

    private static void close(MqttTelemetry target, MqttAsyncClient client) throws Exception {
        when(client.isConnected()).thenReturn(false);
        target.close();
    }
}
