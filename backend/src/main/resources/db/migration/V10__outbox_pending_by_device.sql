CREATE INDEX ix_telemetry_outbox_pending_by_device ON telemetry_outbox(device_id, completed_at);
