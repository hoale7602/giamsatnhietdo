package vn.iot.thermo;

import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "app.telemetry-store", havingValue = "sql")
class SqlTemperatureStore implements TemperatureStore {
    private static final RowMapper<Dtos.Measurement> MEASUREMENT = (row, index) ->
        new Dtos.Measurement(row.getString("device_id"), row.getBoolean("sensor_ok"),
            row.getObject("temperature_c", Double.class), row.getLong("sampled_at"), row.getLong("received_at"),
            row.getString("sample_id"), row.getString("boot_id"), row.getObject("sample_sequence", Long.class));

    private final JdbcTemplate jdbc;
    private final DeviceRepository devices;

    SqlTemperatureStore(JdbcTemplate jdbc, DeviceRepository devices) {
        this.jdbc = jdbc;
        this.devices = devices;
    }

    @Override @Transactional
    public Dtos.Measurement save(Dtos.Measurement measurement) {
        devices.lockById(measurement.deviceId()).orElseThrow(ApiException::notFound);
        var current = latest(measurement.deviceId());
        boolean isLatest = current.map(m -> measurement.sampledAt() > m.sampledAt()).orElse(true);
        write(measurement, isLatest);
        return isLatest ? measurement : current.orElseThrow();
    }

    // Callers hold the device row lock through commit.
    void write(Dtos.Measurement m, boolean live) {
        if (live) writeLatest(m);
        writeHistory(m);
    }

    void writeLatest(Dtos.Measurement m) {
        writePoint("telemetry_latest", "device_id=?", "sampled_at < ?", m, false);
    }

    void writeHistory(Dtos.Measurement m) {
        if (m.sensorOk()) writePoint("telemetry_history", "device_id=? AND utc_minute=?", "sampled_at > ?", m, true);
    }

    private void writePoint(String table, String key, String comparison, Dtos.Measurement m, boolean history) {
        long minute = m.sampledAt() / 60_000;
        String update = "UPDATE " + table + " SET sensor_ok=?,temperature_c=?,sampled_at=?,received_at=?,sample_id=?,boot_id=?,sample_sequence=? WHERE "
            + key + " AND " + comparison;
        Object[] values = {m.sensorOk(), m.temperatureC(), m.sampledAt(), m.receivedAt(), m.sampleId(), m.bootId(), m.sampleSequence()};
        var args = new java.util.ArrayList<>(java.util.Arrays.asList(values));
        args.add(m.deviceId());
        if (history) args.add(minute);
        args.add(m.sampledAt());
        if (jdbc.update(update, args.toArray()) != 0) return;
        Object[] keyArgs = history ? new Object[]{m.deviceId(), minute} : new Object[]{m.deviceId()};
        if (jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + key, Integer.class, keyArgs) != 0) return;
        args.removeLast();
        jdbc.update("INSERT INTO " + table + "(sensor_ok,temperature_c,sampled_at,received_at,sample_id,boot_id,sample_sequence,device_id"
            + (history ? ",utc_minute) VALUES(?,?,?,?,?,?,?,?,?)" : ") VALUES(?,?,?,?,?,?,?,?)"), args.toArray());
    }

    @Override public Optional<Dtos.Measurement> latest(String id) {
        return jdbc.query("SELECT * FROM telemetry_latest WHERE device_id=?", MEASUREMENT, id).stream().findFirst();
    }

    @Override public List<Dtos.Measurement> history(String id, long since) {
        return jdbc.query("SELECT * FROM telemetry_history WHERE device_id=? AND sampled_at>=? ORDER BY sampled_at", MEASUREMENT, id, since);
    }

    @Override public void prune(String id, long before) {
        jdbc.update("DELETE FROM telemetry_history WHERE device_id=? AND utc_minute IN "
            + "(SELECT TOP (2000) utc_minute FROM telemetry_history WHERE device_id=? AND sampled_at<? ORDER BY sampled_at)", id, id, before);
    }
}
