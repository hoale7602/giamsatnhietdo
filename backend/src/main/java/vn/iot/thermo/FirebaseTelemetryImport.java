package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Component
@ConditionalOnProperty(name = "app.import-firebase", havingValue = "true")
class FirebaseTelemetryImport implements ApplicationRunner {
    private final DeviceRepository devices;
    private final SqlTemperatureStore sql;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final Clock clock;
    private final String url;

    FirebaseTelemetryImport(DeviceRepository devices, SqlTemperatureStore sql, PlatformTransactionManager manager,
                            ObjectMapper json, Clock clock, @Value("${app.firebase-url}") String url) {
        this.devices = devices;
        this.sql = sql;
        this.transaction = new TransactionTemplate(manager);
        this.json = json;
        this.clock = clock;
        this.url = url;
    }

    @Override public void run(ApplicationArguments args) throws Exception {
        long cutoff = clock.millis() - 604_800_000L;
        var log = LoggerFactory.getLogger(getClass());
        var source = new FirebaseTemperatureStore(url, json);
        int total = 0;
        try {
            for (var device : devices.findAll()) {
                String id = device.id;
                var current = source.latest(id);
                var history = source.history(id, cutoff);
                for (int start = 0; start < history.size(); start += 250) {
                    var batch = history.subList(start, Math.min(start + 250, history.size()));
                    transaction.executeWithoutResult(status -> {
                        devices.lockById(id).orElseThrow();
                        for (var point : batch) {
                            if (!id.equals(point.deviceId()) || !point.sensorOk() || point.temperatureC() == null
                                    || !Double.isFinite(point.temperatureC()))
                                throw new IllegalStateException("Invalid Firebase history for " + id);
                            sql.writeHistory(point);
                        }
                    });
                }
                if (current.isPresent()) {
                    var value = current.get();
                    if (!id.equals(value.deviceId())) throw new IllegalStateException("Invalid Firebase latest for " + id);
                    transaction.executeWithoutResult(status -> {
                        devices.lockById(id).orElseThrow();
                        if (sql.latest(id).map(point -> value.sampledAt() > point.sampledAt()).orElse(true))
                            sql.writeLatest(value);
                    });
                }
                var imported = sql.history(id, cutoff - 60_000).stream().collect(java.util.stream.Collectors.toMap(
                    point -> point.sampledAt() / 60_000, point -> point));
                for (var point : history) {
                    var stored = imported.get(point.sampledAt() / 60_000);
                    if (stored == null || stored.sampledAt() > point.sampledAt()
                        || (stored.sampledAt() == point.sampledAt() && !java.util.Objects.equals(stored.temperatureC(), point.temperatureC())))
                        throw new IllegalStateException("Firebase history verification failed for " + id);
                }
                if (current.isPresent() && sql.latest(id).filter(point -> point.sampledAt() >= current.get().sampledAt()).isEmpty())
                    throw new IllegalStateException("Firebase latest verification failed for " + id);
                total += history.size();
                log.info("Firebase import verified device={} sourceMinutes={} hasLatest={}", id, history.size(), current.isPresent());
            }
        } finally {
            source.close();
        }
        log.info("Firebase import complete, verified {} history points", total);
    }
}
