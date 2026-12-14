package vn.iot.thermo;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

// Deliberately in test sources only. Production never falls back to local readings.
public class TestTemperatureStore implements TemperatureStore {
    private final Map<String, Dtos.Measurement> latest = new ConcurrentHashMap<>();
    private final Map<String, SortedMap<Long, Dtos.Measurement>> history = new ConcurrentHashMap<>();
    public boolean unavailable;
    @Override public synchronized Dtos.Measurement save(Dtos.Measurement m) {
        if (unavailable) throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Firebase unavailable for test");
        latest.compute(m.deviceId(),(id,old)->old==null||m.sampledAt()>old.sampledAt()?m:old);
        if (m.sensorOk()) history.computeIfAbsent(m.deviceId(), id -> new TreeMap<>()).compute(m.sampledAt()/60_000,(minute,old)->old==null||m.sampledAt()<old.sampledAt()?m:old);
        return latest.get(m.deviceId());
    }
    @Override public Optional<Dtos.Measurement> latest(String id) { return Optional.ofNullable(latest.get(id)); }
    @Override public List<Dtos.Measurement> history(String id, long since) { return history.getOrDefault(id, new TreeMap<>()).values().stream().filter(m -> m.sampledAt() >= since).toList(); }
    @Override public void prune(String id, long before) { history.computeIfPresent(id, (key, values) -> { values.values().removeIf(m -> m.sampledAt() < before); return values; }); }
}
