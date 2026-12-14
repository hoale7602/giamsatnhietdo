package vn.iot.thermo;

/** Display freshness is separate from whether Telegram alerts are enabled. */
final class DeviceConnection {
    static final int DEFAULT_TIMEOUT_SECONDS = 120;
    static final int DELAYED_MS = 30_000;
    static final int RECOVERY_MIN_MS = 3_000;
    static final int RECOVERY_WINDOW_MS = 15_000;
    record Policy(int freshMs, int delayedMs, int recoveryMinMs, int recoveryWindowMs) {}
    private DeviceConnection() {}
    static int freshness(Integer interval) { return Integer.valueOf(5).equals(interval) ? 12_000 : 10_000; }
    static int timeout(int seconds) { return seconds >= 15 && seconds <= 3600 ? seconds : DEFAULT_TIMEOUT_SECONDS; }
    static Policy policy(Device d) { return new Policy(freshness(d.reportIntervalSeconds), DELAYED_MS, RECOVERY_MIN_MS, RECOVERY_WINDOW_MS); }
    static String dataState(Device device, long now) {
        if (!"APPROVED".equals(device.status)) return "INACTIVE";
        if (device.lastSeenAt == null) return "WAITING";
        long age = Math.max(0, now - device.lastSeenAt);
        if (device.lastSampledAt != null) age = Math.max(age, now - device.lastSampledAt);
        return age < freshness(device.reportIntervalSeconds) ? "FRESH" : age < DELAYED_MS ? "AGING" : "DELAYED";
    }
    static String receptionState(Device d, long now, int timeoutSeconds) {
        if (!"APPROVED".equals(d.status)) return "INACTIVE";
        if (d.receptionInterruptedAt != null) return recovering(d, now) ? "RECOVERING" : "OFFLINE";
        if (d.lastSeenAt == null) return "WAITING";
        return now - d.lastSeenAt >= timeout(timeoutSeconds) * 1000L ? "OFFLINE" : "RECEIVING";
    }
    static String state(Device d, long now, int timeoutSeconds) {
        String reception = receptionState(d, now, timeoutSeconds);
        return "RECEIVING".equals(reception) ? dataState(d, now) : reception;
    }
    static boolean recovering(Device d, long now) {
        return d.recoveryStartedAt != null && now >= d.recoveryStartedAt
            && now - d.recoveryStartedAt <= RECOVERY_WINDOW_MS;
    }
    static void interrupt(Device d, long at) {
        if (d.receptionInterruptedAt == null) d.receptionInterruptedAt = at;
    }
    static void clearCandidate(Device d) {
        d.recoveryStartedAt = null; d.recoverySampledAt = null; d.recoverySampleId = null;
    }
    /** Called only for a distinct, advancing LIVE sample inside its commit transaction. */
    static void accepted(Device d, Dtos.Measurement m, int timeoutSeconds, long now) {
        long timeout = timeout(timeoutSeconds) * 1000L;
        if (d.lastSeenAt != null && m.receivedAt() - d.lastSeenAt >= timeout)
            interrupt(d, d.lastSeenAt + timeout);
        if (d.receptionInterruptedAt == null) return;
        if (now - m.sampledAt() >= freshness(d.reportIntervalSeconds)
            || now - m.receivedAt() >= freshness(d.reportIntervalSeconds)) {
            clearCandidate(d); return;
        }
        if (d.recoveryStartedAt == null || m.receivedAt() - d.recoveryStartedAt > RECOVERY_WINDOW_MS) {
            d.recoveryStartedAt = m.receivedAt(); d.recoverySampledAt = m.sampledAt(); d.recoverySampleId = m.sampleId();
        } else if (m.receivedAt() - d.recoveryStartedAt >= RECOVERY_MIN_MS
            && d.recoverySampledAt != null && m.sampledAt() > d.recoverySampledAt
            && m.sampleId() != null && !m.sampleId().equals(d.recoverySampleId)) {
            d.receptionInterruptedAt = null; clearCandidate(d);
        }
    }
}
