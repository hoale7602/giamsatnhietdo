package vn.iot.thermo;

import java.util.ArrayDeque;

/** Only live accepted measurements are used; a restart deliberately requires a fresh full window. */
final class AlertWindow {
    private record Sample(long at, double value) {}
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    final long revision;
    private final long duration;
    private long startedAt = -1, lastSampleAt = -1, lastReceivedAt = -1;
    private double sum;
    private int freshness = DeviceConnection.freshness(null);
    AlertWindow(long revision, int minutes) { this.revision = revision; duration = minutes * 60_000L; }
    void accept(Dtos.Measurement m) { accept(m, null); }
    void accept(Dtos.Measurement m, Integer interval) {
        freshness = DeviceConnection.freshness(interval);
        if (m.sampledAt() <= lastSampleAt) return;
        if (lastReceivedAt >= 0 && (m.receivedAt() - lastReceivedAt >= freshness || m.sampledAt() - lastSampleAt >= freshness)) reset();
        lastSampleAt = m.sampledAt(); lastReceivedAt = m.receivedAt();
        if (!m.sensorOk() || m.temperatureC() == null || !Double.isFinite(m.temperatureC())) { clearSamples(); return; }
        if (startedAt < 0) startedAt = m.sampledAt();
        samples.addLast(new Sample(m.sampledAt(), m.temperatureC())); sum += m.temperatureC();
        while (!samples.isEmpty() && samples.getFirst().at() < m.sampledAt() - duration) sum -= samples.removeFirst().value();
        // A bounded fail-closed buffer also protects against a misconfigured high-rate device.
        if (samples.size() > 60_000) clearSamples();
    }
    void expire(long now) { if (lastReceivedAt >= 0 && now - lastReceivedAt >= freshness) reset(); }
    boolean ready() { return startedAt >= 0 && lastSampleAt - startedAt >= duration && !samples.isEmpty(); }
    boolean noData() { return samples.isEmpty(); }
    Double average() { return samples.isEmpty() ? null : sum / samples.size(); }
    int size() { return samples.size(); }
    Long evaluatedAt() { return lastReceivedAt < 0 ? null : lastReceivedAt; }
    long collectedSeconds() { return startedAt < 0 ? 0 : Math.max(0, (lastSampleAt - startedAt) / 1000); }
    private void clearSamples() { samples.clear(); sum = 0; startedAt = -1; }
    private void reset() { clearSamples(); lastSampleAt = -1; lastReceivedAt = -1; }
}
