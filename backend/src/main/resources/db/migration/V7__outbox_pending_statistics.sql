-- Cover pending statistics without looking up payload rows while workers update leases.
-- A key lookup from the ready index to the primary key can otherwise deadlock
-- with a worker updating the primary key and then the ready index.
CREATE INDEX ix_telemetry_outbox_pending_stats ON telemetry_outbox(completed_at, consumer, created_at);
