package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Validator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.HashSet;
import java.util.Set;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.mqtt.enabled", havingValue = "true")
class MqttTelemetry {
    private static final String PREFIX = "thermolink/v1/devices/";
    private static final String FILTER = PREFIX + "+/telemetry";
    private static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(MqttTelemetry.class);
    private static final int WORKERS = 4;
    private static final long MAX_QUEUE_WAIT_MS = 1000;

    record Message(String type, String requestId, Dtos.Reading reading) {}
    record Ack(String requestId, int code, Dtos.Measurement measurement,
               @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String reason) {
        Ack(String requestId, int code, Dtos.Measurement measurement) { this(requestId, code, measurement, null); }
    }
    private record Delivery(String device, Message message, int packetId, int qos, long epoch, long started) {}

    private final TelemetryService telemetry;
    private final DeviceRepository devices;
    private final ObjectMapper json;
    private final Validator validator;
    private final MqttAsyncClient client;
    private final MqttConnectOptions options = new MqttConnectOptions();
    private volatile boolean subscribed;
    private final AtomicLong lastTimingLog = new AtomicLong(System.nanoTime() - TimeUnit.MINUTES.toNanos(1));
    private final Object sessionLock = new Object();
    private final Set<Integer> inFlight = new HashSet<>();
    private long epoch;
    private boolean reconnectRequested;
    // Probes may be replayed in bursts after a durable MQTT session reconnects.
    // Keep them out of every per-device measurement lane.
    private final ThreadPoolExecutor probeWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(8), Thread.ofPlatform().daemon().name("thermolink-mqtt-probe").factory());
    private final ThreadPoolExecutor[] ingestWorkers = new ThreadPoolExecutor[WORKERS];
    private final java.util.concurrent.ScheduledExecutorService connectionWorker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon().name("thermolink-mqtt-connect").factory());

    @Autowired MqttTelemetry(TelemetryService telemetry, DeviceRepository devices, ObjectMapper json, Validator validator,
                  @Value("${app.mqtt.uri}") String uri, @Value("${app.mqtt.username}") String username,
                  @Value("${app.mqtt.password}") String password, @Value("${app.mqtt.ca-file}") String caFile,
                  @Value("${app.telemetry-store}") String store) throws Exception {
        this(telemetry, devices, json, validator, createClient(uri, password, caFile, store));
        options.setUserName(username);
        options.setPassword(password.toCharArray());
        options.setCleanSession(false);
        options.setConnectionTimeout(4);
        options.setKeepAliveInterval(15);
        options.setMaxInflight(64);
        options.setHttpsHostnameVerificationEnabled(true);
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var input = Files.newInputStream(Path.of(caFile))) {
            trust.setCertificateEntry("mqtt-ca", CertificateFactory.getInstance("X.509").generateCertificate(input));
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        options.setSocketFactory(tls.getSocketFactory());
    }

    private static MqttAsyncClient createClient(String uri, String password, String caFile, String store) throws MqttException {
        if (!"sql".equals(store) || !uri.startsWith("ssl://") || password.isBlank() || caFile.isBlank())
            throw new IllegalArgumentException("MQTT requires SQL, an ssl:// URI, credentials and a CA file.");
        return new MqttAsyncClient(uri, "thermolink-backend", new MemoryPersistence());
    }

    MqttTelemetry(TelemetryService telemetry, DeviceRepository devices, ObjectMapper json, Validator validator, MqttAsyncClient client) {
        this.telemetry = telemetry;
        this.devices = devices;
        this.json = json;
        this.validator = validator;
        this.client = client;
        for (int i = 0; i < WORKERS; i++) {
            ingestWorkers[i] = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8),
                Thread.ofPlatform().daemon().name("thermolink-mqtt-ingest-" + i).factory());
        }
    }

    @PostConstruct void initialize() {
        client.setManualAcks(true);
        client.setCallback(new MqttCallback() {
            @Override public void connectionLost(Throwable cause) {
                invalidateSession();
                LOG.warn("MQTT backend session lost; error={}", cause == null ? "unknown" : cause.getClass().getSimpleName());
            }
            @Override public void deliveryComplete(IMqttDeliveryToken token) {}
            @Override public void messageArrived(String topic, MqttMessage message) {
                try { receive(topic, message); }
                catch (RuntimeException error) {
                    // Malformed input must not tear down the shared subscriber.
                    LOG.error("MQTT callback rejected packet; error={}", error.getClass().getSimpleName());
                }
            }
        });
        connectionWorker.scheduleWithFixedDelay(this::connect, 500, 3000, TimeUnit.MILLISECONDS);
    }

    void connect() {
        try {
            boolean recycle;
            synchronized (sessionLock) { recycle = reconnectRequested; }
            if (recycle && client.isConnected()) {
                invalidateSession();
                client.disconnectForcibly(0, 1000, false);
            }
            if (!client.isConnected()) {
                invalidateSession();
                client.connect(options).waitForCompletion(6000);
            }
            if (!subscribed) {
                var subscription = client.subscribe(FILTER, 1);
                subscription.waitForCompletion(4000);
                subscribed = subscription.getGrantedQos()[0] == 1;
                if (subscribed) LOG.info("MQTT telemetry subscription ready");
                else LOG.warn("MQTT broker denied telemetry subscription");
            }
        } catch (MqttException e) {
            LOG.warn("MQTT connection/subscription unavailable, reason={}", e.getReasonCode());
        }
    }

    private void invalidateSession() {
        synchronized (sessionLock) {
            ++epoch;
            inFlight.clear();
            reconnectRequested = false;
            subscribed = false;
            probeWorker.getQueue().clear();
            for (var worker : ingestWorkers) worker.getQueue().clear();
        }
    }

    void receive(String topic, MqttMessage packet) {
        if (packet == null) return;
        long packetEpoch;
        synchronized (sessionLock) {
            if (reconnectRequested) return;
            packetEpoch = epoch;
            if (packet.getQos() > 0 && !inFlight.add(packet.getId())) return;
        }
        String device = "";
        Message message = null;
        if (topic != null && topic.startsWith(PREFIX) && topic.endsWith("/telemetry") &&
            topic.length() >= PREFIX.length() + "/telemetry".length() && !packet.isRetained() && packet.getPayload().length <= 2048) {
            device = topic.substring(PREFIX.length(), topic.length() - "/telemetry".length());
            if (device.matches(UUID)) {
                try { message = json.readValue(packet.getPayload(), Message.class); }
                catch (java.io.IOException ignored) { /* Discard malformed messages from this broker session. */ }
            }
        }
        var delivery = new Delivery(device, message, packet.getId(), packet.getQos(), packetEpoch, System.nanoTime());
        if (message == null || message.requestId() == null || !message.requestId().matches("[a-fA-F0-9-]{1,64}")) {
            respond(delivery, null);
            return;
        }
        try {
            var lane = "probe".equals(message.type()) ? probeWorker : ingestWorkers[Math.floorMod(device.hashCode(), WORKERS)];
            lane.execute(() -> process(delivery));
        } catch (RejectedExecutionException e) {
            unavailable(delivery, "queue full");
        }
    }

    private void unavailable(Delivery delivery, String reason) {
        boolean queued = respond(delivery, new Ack(delivery.message().requestId(), 503, null));
        String kind = switch (String.valueOf(delivery.message().type())) {
            case "probe" -> "probe";
            case "history" -> "history";
            case "live" -> "live";
            default -> "invalid";
        };
        LOG.warn("MQTT ingest unavailable device={} rid={} reason={} type={} waitMs={} queued={}",
            delivery.device(), delivery.message().requestId(), reason, kind, elapsedMs(delivery.started()), queued);
    }

    private void process(Delivery delivery) {
        synchronized (sessionLock) { if (delivery.epoch() != epoch || reconnectRequested) return; }
        if (elapsedMs(delivery.started()) > MAX_QUEUE_WAIT_MS) {
            unavailable(delivery, "queue wait exceeded");
            return;
        }
        String deviceId = delivery.device();
        Message message = delivery.message();
        String type = "probe".equals(message.type()) ? "probe" : "history".equals(message.type()) ? "history"
            : "live".equals(message.type()) ? "live" : "invalid";
        int code = 200;
        String reason = null;
        Dtos.Measurement measurement = null;
        long storeMs = -1;
        try {
            if ("probe".equals(type)) {
                if (!devices.findById(deviceId).filter(d -> "APPROVED".equals(d.status)).isPresent()) throw ApiException.forbidden();
            } else {
                boolean history = "history".equals(type);
                var reading = message.reading();
                if ("invalid".equals(type) || reading == null || !validator.validate(reading).isEmpty()
                    || reading.bootId() == null || reading.sampleSequence() == null)
                    throw ApiException.badRequest("Bản tin MQTT không hợp lệ.");
                long storeStarted = System.nanoTime();
                try {
                    measurement = telemetry.acceptMqtt(deviceId, reading, history).measurement();
                } finally {
                    storeMs = elapsedMs(storeStarted);
                }
            }
        } catch (ApiException e) { code = e.status.value(); reason = e.reason; }
        catch (RuntimeException e) {
            code = 503;
            LOG.warn("MQTT sample could not be committed for {}, error={}", deviceId, e.getClass().getSimpleName());
        }
        long publishStarted = System.nanoTime();
        boolean queued = respond(delivery, new Ack(message.requestId(), code, measurement, reason));
        long totalMs = elapsedMs(delivery.started());
        long publishMs = elapsedMs(publishStarted);
        var level = totalMs >= 500 || !queued || code >= 500 ? org.slf4j.event.Level.WARN : org.slf4j.event.Level.DEBUG;
        long previous = lastTimingLog.get(), now = System.nanoTime();
        if (level == org.slf4j.event.Level.DEBUG && now - previous >= TimeUnit.MINUTES.toNanos(1) && lastTimingLog.compareAndSet(previous, now))
            level = org.slf4j.event.Level.INFO;
        LOG.atLevel(level).log("MQTT ACK rid={} device={} type={} code={} storeMs={} ackQueueMs={} totalMs={} queued={}",
            message.requestId(), deviceId, type, code, storeMs, publishMs, totalMs, queued);
    }

    private boolean respond(Delivery delivery, Ack ack) {
        synchronized (sessionLock) {
            if (delivery.epoch() != epoch || reconnectRequested || !client.isConnected()) return false;
            try {
                if (ack != null) publishAck(delivery.device(), ack);
                if (delivery.qos() > 0) {
                    client.messageArrivedComplete(delivery.packetId(), delivery.qos());
                    inFlight.remove(delivery.packetId());
                }
                return true;
            } catch (Exception e) {
                // Leave the inbound packet unacknowledged so the broker can redeliver it on reconnect.
                LOG.warn("MQTT acknowledgement queue failed for {}, packet={}, error={}",
                    delivery.device(), delivery.packetId(), e.getClass().getSimpleName());
                reconnectRequested = true;
                return false;
            }
        }
    }

    private void publishAck(String deviceId, Ack ack) throws MqttException, java.io.IOException {
            final String requestId = ack.requestId();
            final long ackStarted = System.nanoTime();
            // The listener is associated before publication, including an immediate completion.
            client.publish(PREFIX + deviceId + "/ack", json.writeValueAsBytes(ack), 1, false,
                requestId, new IMqttActionListener() {
                    public void onSuccess(IMqttToken token) {
                        long ms = elapsedMs(ackStarted);
                        if (ms >= 1000) LOG.warn("MQTT ACK broker-delivered rid={} ms={}", requestId, ms);
                        else LOG.debug("MQTT ACK broker-delivered rid={} ms={}", requestId, ms);
                    }
                    public void onFailure(IMqttToken token, Throwable error) {
                        LOG.warn("MQTT ACK delivery failed rid={} ms={} error={}", requestId, elapsedMs(ackStarted), error.getClass().getSimpleName());
                    }
                });
    }

    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    void verifyCredential(String username, String password) throws MqttException, InterruptedException {
        var testOptions = new MqttConnectOptions();
        testOptions.setUserName(username);
        testOptions.setPassword(password.toCharArray());
        testOptions.setConnectionTimeout(3);
        testOptions.setSocketFactory(options.getSocketFactory());
        testOptions.setHttpsHostnameVerificationEnabled(true);
        // HUP is asynchronous. Give the broker time to reload before the first login.
        Thread.sleep(500);
        for (int attempt = 1; ; attempt++) {
            try (var test = new MqttClient(client.getServerURI(), MqttClient.generateClientId(), new MemoryPersistence())) {
                test.setTimeToWait(3500);
                test.connect(testOptions);
                test.disconnect();
                return;
            } catch (MqttException e) {
                if (attempt >= 2) throw e;
                Thread.sleep(350);
            }
        }
    }

    @PreDestroy void close() throws MqttException {
        connectionWorker.shutdownNow();
        invalidateSession();
        probeWorker.shutdownNow();
        for (var worker : ingestWorkers) worker.shutdownNow();
        try {
            if (client.isConnected()) client.disconnect().waitForCompletion(3000);
            client.close();
        } finally { subscribed = false; }
    }
}
