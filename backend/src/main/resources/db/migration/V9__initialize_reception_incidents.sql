-- A separate migration/batch: SQL Server compiles references to columns before
-- executing ALTER TABLE statements in the same batch.
-- Existing open incidents must still require two samples after deployment.
UPDATE devices SET reception_interrupted_at = (
    SELECT e.started_at FROM connection_alert_rules r
    JOIN connection_alert_episodes e ON e.id = r.active_episode_id
    WHERE r.device_id = devices.id AND e.ended_at IS NULL
) WHERE EXISTS (
    SELECT 1 FROM connection_alert_rules r
    JOIN connection_alert_episodes e ON e.id = r.active_episode_id
    WHERE r.device_id = devices.id AND e.ended_at IS NULL
);
