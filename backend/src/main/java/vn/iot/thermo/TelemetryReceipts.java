package vn.iot.thermo;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

@Repository
class TelemetryReceipts {
    record Receipt(String sampleId, long sampledAt, long receivedAt, String hash, boolean completed, boolean live) {}
    private final JdbcTemplate jdbc;
    TelemetryReceipts(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    Optional<Receipt> find(String deviceId, String sampleId) {
        // These identifiers are ASCII. Convert the parameter so SQL Server can seek the varchar key.
        return jdbc.query("SELECT * FROM telemetry_receipts WHERE device_id=CAST(? AS varchar(36)) AND sample_id=CAST(? AS varchar(64))", (r,n) ->
            new Receipt(r.getString("sample_id"),r.getLong("sampled_at"),r.getLong("received_at"),r.getString("payload_hash"),r.getBoolean("completed"),r.getBoolean("accepted_live")),deviceId,sampleId).stream().findFirst();
    }
    Receipt create(String deviceId, String sampleId, long sampledAt, long receivedAt, String hash) {
        jdbc.update("INSERT INTO telemetry_receipts(device_id,sample_id,sampled_at,received_at,payload_hash,completed,accepted_live) VALUES(?,?,?,?,?,?,?)",
            deviceId,sampleId,sampledAt,receivedAt,hash,false,false);
        return new Receipt(sampleId,sampledAt,receivedAt,hash,false,false);
    }
    void complete(String deviceId, String sampleId, boolean live) {
        jdbc.update("UPDATE telemetry_receipts SET completed=?,accepted_live=? WHERE device_id=CAST(? AS varchar(36)) AND sample_id=CAST(? AS varchar(64))",true,live,deviceId,sampleId);
    }
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000, scheduler = "maintenanceScheduler")
    void cleanup() { prune(System.currentTimeMillis()-691_200_000); }
    void prune(long before) {
        var keys=jdbc.query("SELECT TOP (2000) device_id,sample_id FROM telemetry_receipts WHERE received_at<? ORDER BY received_at",(r,n)->new String[]{r.getString(1),r.getString(2)},before);
        if (!keys.isEmpty()) jdbc.batchUpdate("DELETE FROM telemetry_receipts WHERE device_id=CAST(? AS varchar(36)) AND sample_id=CAST(? AS varchar(64)) AND received_at<?",
            keys,2000,(s,key)->{s.setString(1,key[0]);s.setString(2,key[1]);s.setLong(3,before);});
    }
}
