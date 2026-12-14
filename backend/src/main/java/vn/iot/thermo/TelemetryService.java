package vn.iot.thermo;

import java.util.List;
import java.util.Locale;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TelemetryService {
    public record Accepted(Dtos.Measurement measurement) {}
    record SqlCommit(Dtos.Measurement measurement, boolean newlyLive) {}
    private final DeviceService devices;
    private final DeviceRepository repository;
    private final TemperatureStore store;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final TransactionTemplate sqlIngest;
    private final TelemetryReceipts receipts;
    private final Clock clock;
    private final TelemetryOutbox outbox;
    private final ConnectionAlertStore connectionRules;
    public TelemetryService(DeviceService devices, DeviceRepository repository, TemperatureStore store, ApplicationEventPublisher events, PlatformTransactionManager manager, TelemetryReceipts receipts, Clock clock, TelemetryOutbox outbox, ConnectionAlertStore connectionRules) {
        this.devices = devices; this.repository = repository; this.store = store; this.events = events;
        this.receipts = receipts;
        this.clock = clock;
        this.outbox = outbox;
        this.connectionRules = connectionRules;
        transaction = new TransactionTemplate(manager);
        sqlIngest = new TransactionTemplate(manager);
        sqlIngest.setTimeout(3);
    }
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Dtos.Measurement accept(String suppliedDeviceId, String authorization, Dtos.Reading r) {
        return accept(suppliedDeviceId, authorization, r, false);
    }
    public Dtos.Measurement accept(String suppliedDeviceId, String authorization, Dtos.Reading r, boolean historyOnly) {
        IngestDiagnostics.stage("SQL_AUTH");
        String deviceId=devices.authenticate(suppliedDeviceId, authorization, true).id;
        return acceptReading(deviceId, authorization, r, historyOnly);
    }

    SqlCommit acceptMqtt(String deviceId, Dtos.Reading reading, boolean historyOnly) {
        if (!(store instanceof SqlTemperatureStore sql)) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MQTT yêu cầu kho SQL.");
        return acceptSql(sql, deviceId, null, reading, historyOnly, true, sampleIdentity(reading));
    }

    private record SampleIdentity(String boot, String id, String hash) {}

    private static SampleIdentity sampleIdentity(Dtos.Reading r) {
        IngestDiagnostics.stage("VALIDATE");
        if (r.sensorOk() != (r.temperatureC() != null) || (r.temperatureC() != null && !Double.isFinite(r.temperatureC())))
            throw ApiException.badRequest("Trạng thái cảm biến và nhiệt độ không khớp.");
        if ((r.bootId()==null)!=(r.sampleSequence()==null) || (r.bootId()!=null && (!r.bootId().matches("[a-fA-F0-9]{32}") || r.sampleSequence()<=0 || r.sampleSequence()>4294967295L)))
            throw ApiException.badRequest("bootId và sampleSequence phải được gửi cùng nhau và hợp lệ.");
        String boot = r.bootId()==null ? null : r.bootId().toLowerCase(Locale.ROOT);
        String sampleId = boot==null ? "legacy-"+r.sampledAt() : boot+"-"+r.sampleSequence();
        IngestDiagnostics.sample(sampleId);
        String hash = Secrets.hash(r.sampledAt()+":"+r.sensorOk()+":"+(r.temperatureC()==null?"null":Double.toHexString(r.temperatureC())));
        return new SampleIdentity(boot, sampleId, hash);
    }

    private SqlCommit acceptSql(SqlTemperatureStore sql, String deviceId, String authorization, Dtos.Reading r,
                               boolean historyOnly, boolean mqtt, SampleIdentity identity) {
        var result = sqlIngest.execute(tx -> {
                IngestDiagnostics.stage("SQL_DEVICE_LOCK");
                var device = repository.lockById(deviceId).orElseThrow(ApiException::unauthorized);
                if (mqtt) {
                    if (!"APPROVED".equals(device.status)) throw ApiException.forbidden();
                } else {
                    devices.authenticate(deviceId, authorization, true);
                }
                IngestDiagnostics.stage("SQL_RECEIPT_LOOKUP");
                var existing = receipts.find(deviceId, identity.id());
                if (existing.isPresent()) {
                    checkHash(existing.get(), identity.hash());
                    if (existing.get().completed()) return new SqlCommit(measurement(deviceId, r, identity.boot(), existing.get()), false);
                }
                validateTime(r.sampledAt(), historyOnly);
                var receipt = existing.orElseGet(() -> receipts.create(deviceId, identity.id(), r.sampledAt(), clock.millis(), identity.hash()));
                var measurement = measurement(deviceId, r, identity.boot(), receipt);
                boolean live = !historyOnly && (device.lastSampledAt == null || r.sampledAt() > device.lastSampledAt)
                    && sql.latest(deviceId).map(current -> r.sampledAt() > current.sampledAt()).orElse(true);
                IngestDiagnostics.stage("SQL_WRITE");
                sql.write(measurement, live);
                if (live) updateDevice(device, r, measurement, mqtt ? "MQTT" : "HTTP");
                receipts.complete(deviceId, identity.id(), live);
                IngestDiagnostics.stage("SQL_OUTBOX");
                if (live) outbox.append(measurement);
                IngestDiagnostics.stage("SQL_COMMIT");
                return new SqlCommit(measurement, live);
        });
        IngestDiagnostics.stage("RESPONSE");
        return result;
    }

    private Dtos.Measurement acceptReading(String deviceId, String authorization, Dtos.Reading r, boolean historyOnly) {
        var identity = sampleIdentity(r);
        if (store instanceof SqlTemperatureStore sql)
            return acceptSql(sql, deviceId, authorization, r, historyOnly, false, identity).measurement();
        String boot = identity.boot(), sampleId = identity.id(), hash = identity.hash();
        if (historyOnly) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Gửi bù yêu cầu kho SQL.");
        IngestDiagnostics.stage("SQL_RECEIPT_LOOKUP");
        var existing = receipts.find(deviceId,sampleId);
        if (existing.isPresent()) {
            checkHash(existing.get(),hash);
            if (existing.get().completed()) { IngestDiagnostics.stage("DUPLICATE_ACK"); return measurement(deviceId,r,boot,existing.get()); }
        }
        IngestDiagnostics.stage("SQL_CLAIM");
        var receipt = transaction.execute(tx -> {
            lockAndAuthenticate(deviceId,authorization);
            var found=receipts.find(deviceId,sampleId);
            if (found.isPresent()) {
                checkHash(found.get(),hash);
                if (!found.get().completed()) validateTime(r.sampledAt(), false);
                return found.get();
            }
            validateTime(r.sampledAt(), false);
            return receipts.create(deviceId,sampleId,r.sampledAt(),clock.millis(),hash);
        });
        Dtos.Measurement m=measurement(deviceId,r,boot,receipt);
        if (receipt.completed()) { IngestDiagnostics.stage("DUPLICATE_ACK"); return m; }
        // The durable claim is committed before network I/O; no SQL connection is held.
        IngestDiagnostics.stage("FIREBASE_WRITE");
        Dtos.Measurement storedLatest=store.save(m);
        IngestDiagnostics.stage("SQL_COMMIT_AND_EVENTS");
        Dtos.Measurement result = transaction.execute(tx -> {
            Device d=lockAndAuthenticate(deviceId,authorization);
            var current=receipts.find(deviceId,sampleId).orElseThrow(); checkHash(current,hash);
            if (current.completed()) return measurement(deviceId,r,boot,current);
            boolean live = storedLatest!=null && sampleId.equals(storedLatest.sampleId())
                && (d.lastSampledAt==null || m.sampledAt()>d.lastSampledAt);
            if (live) {
                updateDevice(d, r, m, "HTTP");
            }
            receipts.complete(deviceId,sampleId,live);
            if (live) events.publishEvent(new Accepted(m));
            return m;
        });
        IngestDiagnostics.stage("RESPONSE"); return result;
    }
    private void updateDevice(Device device, Dtos.Reading reading, Dtos.Measurement measurement, String transport) {
        device.reportIntervalSeconds = reading.reportIntervalSeconds();
        DeviceConnection.accepted(device, measurement, connectionRules.timeout(device.id), clock.millis());
        device.lastSeenAt = Math.max(device.lastSeenAt == null ? 0 : device.lastSeenAt, measurement.receivedAt());
        device.lastSampledAt = measurement.sampledAt();
        device.lastSampleId = measurement.sampleId();
        device.uptimeSeconds = reading.uptimeSeconds();
        device.rssi = "ETHERNET".equals(reading.network()) ? null : reading.rssi();
        device.ipAddress = reading.ipAddress();
        device.firmwareVersion = reading.firmwareVersion();
        device.telemetryTransport = transport;
        device.telemetryNetwork = reading.network();
        repository.saveAndFlush(device);
    }
    private Device lockAndAuthenticate(String id,String authorization) {
        repository.lockById(id).orElseThrow(ApiException::unauthorized);
        return devices.authenticate(id,authorization,true);
    }
    private static void checkHash(TelemetryReceipts.Receipt receipt,String hash) {
        if (!receipt.hash().equals(hash)) {
            var error=new ApiException(HttpStatus.CONFLICT,"Mã mẫu đã được sử dụng với dữ liệu khác.");
            IngestDiagnostics.failure("SAMPLE_ID_CONFLICT",error);throw error;
        }
    }
    private static Dtos.Measurement measurement(String id,Dtos.Reading r,String boot,TelemetryReceipts.Receipt receipt) {
        return new Dtos.Measurement(id,r.sensorOk(),r.temperatureC(),r.sampledAt(),receipt.receivedAt(),receipt.sampleId(),boot,r.sampleSequence());
    }
    private void validateTime(long at, boolean historyOnly) {
        long now=clock.millis();
        if(at < now - (historyOnly ? 604_800_000L : 30_000L) || at > now + 5_000) {
            String reason = at < now ? "SAMPLE_TOO_OLD" : "CLOCK_AHEAD";
            var error = new ApiException(HttpStatus.BAD_REQUEST, "Thời gian số đo không hợp lệ. Đồng bộ NTP trên ESP32.", reason);
            IngestDiagnostics.failure(reason, error);
            throw error;
        }
    }
    public Dtos.Measurement latest(String id) { return store.latest(id).orElse(null); }
    public List<Dtos.Measurement> history(String id, String range) {
        long duration = switch (range) { case "1h" -> 3_600_000L; case "24h" -> 86_400_000L; case "7d" -> 604_800_000L; default -> throw ApiException.badRequest("Khoảng thời gian phải là 1h, 24h hoặc 7d."); };
        return store.history(id, clock.millis() - duration);
    }
    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000, scheduler = "maintenanceScheduler")
    public void prune() {
        long cutoff = System.currentTimeMillis() - 604_800_000L;
        for (Device d : repository.findAll()) {
            try { store.prune(d.id, cutoff); }
            catch (RuntimeException e) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Could not prune telemetry for device {}. Will retry next hour.", d.id); }
        }
    }
}
