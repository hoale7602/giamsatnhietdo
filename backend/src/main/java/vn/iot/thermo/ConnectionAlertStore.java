package vn.iot.thermo;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ConnectionAlertStore {
    private final JdbcTemplate jdbc;
    ConnectionAlertStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    record Settings(boolean enabled, int timeoutSeconds, long revision, long monitoringSince, List<String> recipients) {}
    record Episode(String id, String deviceId, String name, String location, long startedAt, Long lastSeenAt) {}
    Settings settings(String id) {
        var rows = jdbc.query("SELECT * FROM connection_alert_rules WHERE device_id=?", (r, i) ->
            new Settings(r.getBoolean("enabled"), r.getInt("timeout_seconds"), r.getLong("revision"), r.getLong("monitoring_since"), List.of()), id);
        if (rows.isEmpty()) return new Settings(false, DeviceConnection.DEFAULT_TIMEOUT_SECONDS, 0, 0, List.of());
        var r = rows.getFirst();
        return new Settings(r.enabled(), r.timeoutSeconds(), r.revision(), r.monitoringSince(),
            jdbc.queryForList("SELECT recipient_id FROM connection_alert_recipients WHERE device_id=? ORDER BY recipient_id", String.class, id));
    }
    List<String> configuredDevices() { return jdbc.queryForList("SELECT device_id FROM connection_alert_rules", String.class); }
    int timeout(String id) {
        return jdbc.queryForList("SELECT timeout_seconds FROM connection_alert_rules WHERE device_id=?", Integer.class, id)
            .stream().findFirst().orElse(DeviceConnection.DEFAULT_TIMEOUT_SECONDS);
    }
    Map<String, Integer> timeouts() {
        Map<String, Integer> result = new HashMap<>();
        jdbc.query("SELECT device_id,timeout_seconds FROM connection_alert_rules", (org.springframework.jdbc.core.RowCallbackHandler) row -> result.put(row.getString(1), row.getInt(2)));
        return result;
    }
    void save(String id, ConnectionAlertDtos.Update value, long revision, long now) {
        jdbc.update("UPDATE telegram_deliveries SET status='CANCELLED',last_error=? WHERE status IN ('PENDING','SENDING') AND event_id IN (SELECT id FROM alert_events WHERE device_id=? AND category='CONNECTION')",
            "Cấu hình cảnh báo mất liên lạc đã thay đổi.", id);
        if (jdbc.update("UPDATE connection_alert_rules SET enabled=?,timeout_seconds=?,revision=?,monitoring_since=? WHERE device_id=?",
            value.enabled(), value.timeoutSeconds(), revision, now, id) == 0)
            jdbc.update("INSERT INTO connection_alert_rules(device_id,enabled,timeout_seconds,revision,monitoring_since) VALUES(?,?,?,?,?)",
                id, value.enabled(), value.timeoutSeconds(), revision, now);
        jdbc.update("DELETE FROM connection_alert_recipients WHERE device_id=?", id);
        for (String recipient : new LinkedHashSet<>(value.recipientIds()))
            jdbc.update("INSERT INTO connection_alert_recipients(device_id,recipient_id) VALUES(?,?)", id, recipient);
    }
    Optional<Episode> active(String id) {
        return jdbc.query("SELECT e.* FROM connection_alert_episodes e JOIN connection_alert_rules r ON r.active_episode_id=e.id WHERE r.device_id=? AND e.ended_at IS NULL",
            (r, i) -> new Episode(r.getString("id"), id, r.getString("device_name"), r.getString("location"), r.getLong("started_at"), r.getObject("last_seen_at", Long.class)), id).stream().findFirst();
    }
    Episode open(Device device, long now, long revision, Long lastSeenBeforeLoss) {
        var e = new Episode(UUID.randomUUID().toString(), device.id, device.name, device.location, now, lastSeenBeforeLoss);
        jdbc.update("INSERT INTO connection_alert_episodes(id,device_id,device_name,location,started_at,last_seen_at,rule_revision) VALUES(?,?,?,?,?,?,?)",
            e.id(), e.deviceId(), e.name(), e.location(), now, e.lastSeenAt(), revision);
        jdbc.update("UPDATE connection_alert_rules SET active_episode_id=? WHERE device_id=?", e.id(), device.id);
        return e;
    }
    void close(Episode e, long now, String reason) {
        jdbc.update("UPDATE connection_alert_episodes SET ended_at=?,end_reason=? WHERE id=? AND ended_at IS NULL", now, reason, e.id());
        jdbc.update("UPDATE connection_alert_rules SET active_episode_id=NULL WHERE device_id=?", e.deviceId());
        jdbc.update("UPDATE telegram_deliveries SET status='CANCELLED',last_error=? WHERE status IN ('PENDING','SENDING') AND event_id IN (SELECT id FROM alert_events WHERE connection_episode_id=? AND kind='ALERT')",
            "Đợt mất liên lạc đã kết thúc.", e.id());
    }
    List<String> notified(String episode) {
        return jdbc.queryForList("SELECT DISTINCT d.recipient_id FROM telegram_deliveries d JOIN alert_events e ON e.id=d.event_id WHERE e.connection_episode_id=? AND e.kind='ALERT' AND d.status='SENT'", String.class, episode);
    }
    void event(Episode e, String kind, long now, String message, List<String> recipients) {
        String key = e.id() + ":CONNECTION:" + kind;
        if (!jdbc.queryForList("SELECT id FROM alert_events WHERE event_key=?", String.class, key).isEmpty()) return;
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO alert_events(id,event_key,device_id,kind,category,connection_episode_id,occurred_at,message) VALUES(?,?,?,?,'CONNECTION',?,?,?)",
            id, key, e.deviceId(), kind, e.id(), now, message);
        for (String recipient : new LinkedHashSet<>(recipients))
            jdbc.update("INSERT INTO telegram_deliveries(id,event_id,recipient_id,status,attempts,next_attempt_at) VALUES(?,?,?,'PENDING',0,?)", UUID.randomUUID().toString(), id, recipient, now);
    }
}
