package vn.iot.thermo;

import java.util.List;
import java.util.Optional;

public interface TemperatureStore {
    /** Returns the authoritative latest after the conditional writes are acknowledged. */
    Dtos.Measurement save(Dtos.Measurement measurement);
    Optional<Dtos.Measurement> latest(String deviceId);
    List<Dtos.Measurement> history(String deviceId, long since);
    void prune(String deviceId, long before);
}
