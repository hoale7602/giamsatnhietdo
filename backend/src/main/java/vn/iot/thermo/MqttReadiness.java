package vn.iot.thermo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

/** Authenticates an independent MQTT/TLS session without publishing telemetry. */
public final class MqttReadiness {
    private MqttReadiness() {}

    public static void main(String[] args) throws Exception {
        var trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var ca = Files.newInputStream(Path.of(args[0]))) {
            trust.setCertificateEntry("mqtt-ca", CertificateFactory.getInstance("X.509").generateCertificate(ca));
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        var options = new MqttConnectOptions();
        options.setUserName(System.getenv().getOrDefault("MQTT_USERNAME", "thermolink-backend"));
        String password = System.getenv("MQTT_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalStateException("Missing MQTT readiness credential");
        options.setPassword(password.toCharArray());
        options.setSocketFactory(tls.getSocketFactory());
        options.setHttpsHostnameVerificationEnabled(true);
        options.setConnectionTimeout(2);
        for (String endpoint : new String[] {"ssl://127.0.0.1:8884", "ssl://" + args[1] + ":8883"}) {
            try (var client = new MqttClient(endpoint, MqttClient.generateClientId(), new MemoryPersistence())) {
                client.setTimeToWait(3000);
                client.connect(options);
                client.disconnect(0);
            }
        }
    }
}
