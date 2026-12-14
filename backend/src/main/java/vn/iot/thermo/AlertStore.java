package vn.iot.thermo;

import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** JDBC tables are intentionally separate from the existing account/device JPA model. */
@Repository
class AlertStore {
    private final JdbcTemplate jdbc;
    AlertStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    JdbcTemplate jdbc() { return jdbc; }
    record Episode(String id, String deviceId, String name, String location, double threshold, int minutes, long startedAt, Long nextReminderAt) {}
    record Job(String id, String eventId, String episodeId, String deviceId, String kind, long occurredAt, String message,
               String recipientId, long botId, long chatId, String recipientStatus, int attempts, String category, String connectionEpisodeId) {}
    private static Long nullableLong(ResultSet r, String column) throws SQLException { long n = r.getLong(column); return r.wasNull() ? null : n; }
    private static Double nullableDouble(ResultSet r, String column) throws SQLException { double n = r.getDouble(column); return r.wasNull() ? null : n; }
    private static final RowMapper<AlertDtos.Recipient> RECIPIENT = (r, i) -> new AlertDtos.Recipient(r.getString("id"), r.getLong("bot_id"), r.getLong("chat_id"),
        r.getString("chat_type"), r.getString("title"), r.getString("name"), r.getString("status"), r.getLong("created_at"), r.getString("last_error"));
    AlertDtos.Rule rule(String deviceId) {
        var values = jdbc.query("SELECT * FROM alert_rules WHERE device_id=?", (r, i) -> new AlertDtos.Rule(deviceId, r.getBoolean("enabled"),
            r.getDouble("threshold_c"), r.getInt("window_minutes"), r.getDouble("threshold_c") - .5, 15, r.getLong("revision"), List.of()), deviceId);
        var rule = values.isEmpty() ? new AlertDtos.Rule(deviceId, false, 30, 5, 29.5, 15, 0, List.of()) : values.getFirst();
        return new AlertDtos.Rule(rule.deviceId(), rule.enabled(), rule.thresholdC(), rule.windowMinutes(), rule.recoveryThresholdC(), 15, rule.revision(),
            jdbc.queryForList("SELECT recipient_id FROM alert_rule_recipients WHERE device_id=? ORDER BY recipient_id", String.class, deviceId));
    }
    List<String> configuredDevices() { return jdbc.queryForList("SELECT device_id FROM alert_rules", String.class); }
    void saveRule(String id, AlertDtos.RuleUpdate r, long revision) {
        if (jdbc.update("UPDATE alert_rules SET enabled=?, threshold_c=?, window_minutes=?, revision=? WHERE device_id=?", r.enabled(), r.thresholdC(), r.windowMinutes(), revision, id) == 0)
            jdbc.update("INSERT INTO alert_rules(device_id,enabled,threshold_c,window_minutes,revision) VALUES(?,?,?,?,?)", id, r.enabled(), r.thresholdC(), r.windowMinutes(), revision);
        jdbc.update("DELETE FROM alert_rule_recipients WHERE device_id=?", id);
        for (String recipient : new LinkedHashSet<>(r.recipientIds())) jdbc.update("INSERT INTO alert_rule_recipients(device_id,recipient_id) VALUES(?,?)", id, recipient);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM alert_states WHERE device_id=?", Integer.class, id) == 0)
            jdbc.update("INSERT INTO alert_states(device_id) VALUES(?)", id);
    }
    List<AlertDtos.Recipient> recipients() { return jdbc.query("SELECT * FROM telegram_recipients ORDER BY created_at DESC, id", RECIPIENT); }
    AlertDtos.Recipient recipient(String id) {
        return jdbc.query("SELECT * FROM telegram_recipients WHERE id=?", RECIPIENT, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }
    void recipientError(String id, String error) { jdbc.update("UPDATE telegram_recipients SET last_error=? WHERE id=?", error, id); }
    Optional<Episode> active(String deviceId) {
        return jdbc.query("SELECT e.*,s.next_reminder_at FROM alert_states s JOIN alert_episodes e ON e.id=s.active_episode_id WHERE s.device_id=? AND e.ended_at IS NULL",
            (r, i) -> new Episode(r.getString("id"), deviceId, r.getString("device_name"), r.getString("location"), r.getDouble("threshold_c"), r.getInt("window_minutes"),
                r.getLong("started_at"), nullableLong(r, "next_reminder_at")), deviceId).stream().findFirst();
    }
    Episode open(Device device, AlertDtos.Rule rule, long now) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO alert_episodes(id,device_id,device_name,location,threshold_c,window_minutes,started_at) VALUES(?,?,?,?,?,?,?)",
            id, device.id, device.name, device.location, rule.thresholdC(), rule.windowMinutes(), now);
        jdbc.update("UPDATE alert_states SET active_episode_id=?,next_reminder_at=? WHERE device_id=?", id, now + 900_000, device.id);
        return new Episode(id, device.id, device.name, device.location, rule.thresholdC(), rule.windowMinutes(), now, now + 900_000);
    }
    void close(Episode episode, long now, String reason) {
        jdbc.update("UPDATE alert_episodes SET ended_at=?,end_reason=? WHERE id=? AND ended_at IS NULL", now, reason, episode.id());
        jdbc.update("UPDATE alert_states SET active_episode_id=NULL,next_reminder_at=NULL WHERE device_id=?", episode.deviceId());
        jdbc.update("UPDATE telegram_deliveries SET status='CANCELLED',last_error=? WHERE status IN ('PENDING','SENDING') AND event_id IN (SELECT id FROM alert_events WHERE episode_id=? AND kind IN ('ALERT','REMINDER'))",
            "Đợt báo động đã kết thúc.", episode.id());
    }
    void postponeReminder(String deviceId, long at) { jdbc.update("UPDATE alert_states SET next_reminder_at=? WHERE device_id=?", at, deviceId); }
    String event(String key, Episode episode, String kind, long now, Double average, String message, List<String> recipients) {
        var existing = jdbc.queryForList("SELECT id FROM alert_events WHERE event_key=?", String.class, key);
        if (!existing.isEmpty()) return existing.getFirst();
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO alert_events(id,event_key,episode_id,device_id,kind,occurred_at,average_c,message) VALUES(?,?,?,?,?,?,?,?)",
            id, key, episode == null ? null : episode.id(), episode == null ? null : episode.deviceId(), kind, now, average, message);
        for (String recipient : new LinkedHashSet<>(recipients)) {
            if ("RECOVERY".equals(kind) && !receivedAlarm(episode.id(), recipient)) continue;
            jdbc.update("INSERT INTO telegram_deliveries(id,event_id,recipient_id,status,attempts,next_attempt_at) VALUES(?,?,?,'PENDING',0,?)", UUID.randomUUID().toString(), id, recipient, now);
        }
        return id;
    }
    boolean receivedAlarm(String episodeId, String recipientId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM telegram_deliveries d JOIN alert_events e ON e.id=d.event_id WHERE e.episode_id=? AND d.recipient_id=? AND d.status='SENT' AND e.kind IN ('ALERT','REMINDER')",
            Integer.class, episodeId, recipientId) > 0;
    }
    List<String> episodeRecipients(String episodeId) {
        return jdbc.queryForList("SELECT DISTINCT d.recipient_id FROM telegram_deliveries d JOIN alert_events e ON e.id=d.event_id WHERE e.episode_id=? AND d.status='SENT' AND e.kind IN ('ALERT','REMINDER')", String.class, episodeId);
    }
    private static final RowMapper<Job> JOB = (r, i) -> new Job(r.getString("id"), r.getString("event_id"), r.getString("episode_id"), r.getString("device_id"),
        r.getString("kind"), r.getLong("occurred_at"), r.getString("message"), r.getString("recipient_id"), r.getLong("bot_id"), r.getLong("chat_id"), r.getString("recipient_status"), r.getInt("attempts"), r.getString("category"), r.getString("connection_episode_id"));
    List<Job> due(long now) {
        return jdbc.query("SELECT d.*,e.episode_id,e.device_id,e.kind,e.category,e.connection_episode_id,e.occurred_at,e.message,r.bot_id,r.chat_id,r.status AS recipient_status FROM telegram_deliveries d JOIN alert_events e ON e.id=d.event_id JOIN telegram_recipients r ON r.id=d.recipient_id " +
            "WHERE (d.status='PENDING' OR (d.status='SENDING' AND d.lease_until<=?)) AND d.next_attempt_at<=? ORDER BY d.next_attempt_at,d.id OFFSET 0 ROWS FETCH NEXT 25 ROWS ONLY", JOB, now, now);
    }
    boolean claim(Job job, long now) {
        return jdbc.update("UPDATE telegram_deliveries SET status='SENDING',attempts=attempts+1,lease_until=? WHERE id=? AND (status='PENDING' OR (status='SENDING' AND lease_until<=?)) AND next_attempt_at<=?", now + 60_000, job.id(), now, now) == 1;
    }
    void defer(Job job, long now, long next) {
        jdbc.update("UPDATE telegram_deliveries SET status='PENDING',next_attempt_at=?,lease_until=NULL WHERE id=? AND (status='PENDING' OR (status='SENDING' AND lease_until<=?))", next, job.id(), now);
    }
    void dismiss(Job job, long now, String status, String reason) {
        jdbc.update("UPDATE telegram_deliveries SET status=?,last_error=?,lease_until=NULL WHERE id=? AND (status='PENDING' OR (status='SENDING' AND lease_until<=?))", status, reason, job.id(), now);
    }
    boolean eligible(Job job, long botId) {
        var recipient = recipient(job.recipientId());
        if (recipient.botId() != botId || !"ACTIVE".equals(recipient.status())) return false;
        if ("TEST".equals(job.kind())) return true;
        if ("CONNECTION".equals(job.category())) return eligibleConnection(job);
        if (jdbc.queryForObject("SELECT COUNT(*) FROM alert_rule_recipients rr JOIN alert_rules r ON r.device_id=rr.device_id WHERE rr.device_id=? AND rr.recipient_id=? AND r.enabled=1", Integer.class, job.deviceId(), job.recipientId()) == 0) return false;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM devices WHERE id=? AND status='APPROVED'", Integer.class, job.deviceId()) == 0) return false;
        if ("RECOVERY".equals(job.kind())) return receivedAlarm(job.episodeId(), job.recipientId());
        return jdbc.queryForObject("SELECT COUNT(*) FROM alert_episodes e JOIN alert_rules r ON r.device_id=e.device_id WHERE e.id=? AND e.ended_at IS NULL AND r.enabled=1", Integer.class, job.episodeId()) > 0;
    }
    private boolean eligibleConnection(Job job) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM connection_alert_recipients rr JOIN connection_alert_rules r ON r.device_id=rr.device_id JOIN devices d ON d.id=r.device_id WHERE rr.device_id=? AND rr.recipient_id=? AND r.enabled=1 AND d.status='APPROVED'",
            Integer.class, job.deviceId(), job.recipientId()) == 0) return false;
        if ("RECOVERY".equals(job.kind())) return jdbc.queryForObject(
            "SELECT COUNT(*) FROM connection_alert_episodes e JOIN connection_alert_rules r ON r.device_id=e.device_id WHERE e.id=? AND e.rule_revision=r.revision AND e.end_reason='RECONNECTED' AND r.active_episode_id IS NULL AND EXISTS (SELECT 1 FROM alert_events a JOIN telegram_deliveries t ON t.event_id=a.id WHERE a.connection_episode_id=e.id AND a.kind='ALERT' AND t.recipient_id=? AND t.status='SENT')",
            Integer.class, job.connectionEpisodeId(), job.recipientId()) > 0;
        return jdbc.queryForObject("SELECT COUNT(*) FROM connection_alert_episodes e JOIN connection_alert_rules r ON r.active_episode_id=e.id WHERE e.id=? AND e.rule_revision=r.revision AND e.ended_at IS NULL", Integer.class, job.connectionEpisodeId()) > 0;
    }
    void finish(String id, String status, long next, Long sentAt, Long messageId, String error) {
        jdbc.update("UPDATE telegram_deliveries SET status=?,next_attempt_at=?,sent_at=?,message_id=?,last_error=?,lease_until=NULL WHERE id=? AND status='SENDING'", status, next, sentAt, messageId, error, id);
    }
    @Transactional
    void sent(Job job, long now, long messageId) {
        // A confirmed HTTP success is authoritative even if cancellation raced the in-flight request.
        jdbc.update("UPDATE telegram_deliveries SET status='SENT',sent_at=?,message_id=?,last_error=NULL,lease_until=NULL WHERE id=? AND status IN ('SENDING','CANCELLED')", now, messageId, job.id());
        if ("CONNECTION".equals(job.category())) { sentConnection(job, now); return; }
        if (job.episodeId() == null || (!"ALERT".equals(job.kind()) && !"REMINDER".equals(job.kind()))) return;
        var recovery = jdbc.queryForList("SELECT e.id FROM alert_events e JOIN alert_episodes p ON p.id=e.episode_id WHERE e.episode_id=? AND e.kind='RECOVERY' AND p.end_reason='RECOVERED'", String.class, job.episodeId());
        if (recovery.isEmpty()) return;
        var recoveryJob = new Job(job.id(), recovery.getFirst(), job.episodeId(), job.deviceId(), "RECOVERY", now, "", job.recipientId(), job.botId(), job.chatId(), job.recipientStatus(), 0, job.category(), null);
        if (eligible(recoveryJob, job.botId())) {
            jdbc.update("INSERT INTO telegram_deliveries(id,event_id,recipient_id,status,attempts,next_attempt_at) SELECT ?,?,?,'PENDING',0,? WHERE NOT EXISTS (SELECT 1 FROM telegram_deliveries WHERE event_id=? AND recipient_id=?)",
                UUID.randomUUID().toString(), recovery.getFirst(), job.recipientId(), now, recovery.getFirst(), job.recipientId());
        }
    }
    private void sentConnection(Job job, long now) {
        if (!"ALERT".equals(job.kind())) return;
        var recovery = jdbc.queryForList("SELECT id FROM alert_events WHERE connection_episode_id=? AND kind='RECOVERY'", String.class, job.connectionEpisodeId());
        if (recovery.isEmpty()) return;
        var followup = new Job(job.id(), recovery.getFirst(), null, job.deviceId(), "RECOVERY", now, "", job.recipientId(), job.botId(), job.chatId(), job.recipientStatus(), 0, "CONNECTION", job.connectionEpisodeId());
        if (eligible(followup, job.botId())) jdbc.update(
            "INSERT INTO telegram_deliveries(id,event_id,recipient_id,status,attempts,next_attempt_at) SELECT ?,?,?,'PENDING',0,? WHERE NOT EXISTS (SELECT 1 FROM telegram_deliveries WHERE event_id=? AND recipient_id=?)",
            UUID.randomUUID().toString(), recovery.getFirst(), job.recipientId(), now, recovery.getFirst(), job.recipientId());
    }
    long cursor(long botId) {
        var cursors = jdbc.queryForList("SELECT next_update_id FROM telegram_cursors WHERE bot_id=?", Long.class, botId);
        return cursors.isEmpty() ? 0 : cursors.getFirst();
    }
    void cursor(long botId, long next) {
        if (jdbc.update("UPDATE telegram_cursors SET next_update_id=? WHERE bot_id=?", next, botId) == 0)
            jdbc.update("INSERT INTO telegram_cursors(bot_id,next_update_id) VALUES(?,?)", botId, next);
    }
    void migrateChat(long botId, long oldId, long newId) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM telegram_recipients WHERE bot_id=? AND chat_id=?", Integer.class, botId, newId) == 0)
            jdbc.update("UPDATE telegram_recipients SET chat_id=?,chat_type='supergroup' WHERE bot_id=? AND chat_id=?", newId, botId, oldId);
        else if (oldId != newId) jdbc.update("UPDATE telegram_recipients SET status='DISABLED',last_error=? WHERE bot_id=? AND chat_id=?", "Nhóm đã chuyển đổi và đã có trong danh sách. Chọn lại người nhận mang ID nhóm mới.", botId, oldId);
    }
    AlertDtos.History history(String deviceId, int page) {
        String where = deviceId == null || deviceId.isBlank() ? "" : " WHERE e.device_id=?";
        var parameters = new ArrayList<Object>(); if (!where.isEmpty()) parameters.add(deviceId);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM alert_events e" + where, Long.class, parameters.toArray());
        parameters.add(page * 25);
        var events = jdbc.query("SELECT e.*,COALESCE(p.device_name,c.device_name) AS device_name,COALESCE(p.end_reason,c.end_reason) AS end_reason FROM alert_events e LEFT JOIN alert_episodes p ON p.id=e.episode_id LEFT JOIN connection_alert_episodes c ON c.id=e.connection_episode_id" + where +
            " ORDER BY e.occurred_at DESC,e.id DESC OFFSET ? ROWS FETCH NEXT 25 ROWS ONLY", (r, i) -> new AlertDtos.Event(r.getString("id"), r.getString("episode_id"),
                r.getString("device_id"), r.getString("device_name"), r.getString("kind"), r.getString("category"), r.getLong("occurred_at"), nullableDouble(r, "average_c"), r.getString("message"), r.getString("end_reason"), List.of()), parameters.toArray());
        var items = events.stream().map(e -> new AlertDtos.Event(e.id(), e.episodeId(), e.deviceId(), e.deviceName(), e.kind(), e.category(), e.occurredAt(), e.averageC(), e.message(), e.endReason(),
            jdbc.query("SELECT d.*,r.name FROM telegram_deliveries d JOIN telegram_recipients r ON r.id=d.recipient_id WHERE d.event_id=? ORDER BY r.name,d.id",
                (r, i) -> new AlertDtos.Delivery(r.getString("id"), r.getString("recipient_id"), r.getString("name"), r.getString("status"), r.getInt("attempts"), nullableLong(r, "sent_at"), r.getString("last_error")), e.id()))).toList();
        return new AlertDtos.History(items, page, 25, total);
    }
}
