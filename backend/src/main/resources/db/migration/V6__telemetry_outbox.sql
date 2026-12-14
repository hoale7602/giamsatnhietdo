CREATE TABLE telemetry_outbox (
    id varchar(36) NOT NULL PRIMARY KEY,
    device_id varchar(36) NOT NULL REFERENCES devices(id),
    sample_id varchar(80) NOT NULL,
    consumer varchar(16) NOT NULL,
    sampled_at bigint NOT NULL,
    created_at bigint NOT NULL,
    payload varchar(2048) NOT NULL,
    available_at bigint NOT NULL,
    lease_until bigint NOT NULL DEFAULT 0,
    lease_token varchar(36) NULL,
    attempts int NOT NULL DEFAULT 0,
    completed_at bigint NULL,
    last_error varchar(100) NULL,
    CONSTRAINT uq_telemetry_outbox_sample UNIQUE(device_id, sample_id, consumer)
);
CREATE INDEX ix_telemetry_outbox_ready ON telemetry_outbox(consumer, completed_at, available_at, lease_until);
CREATE INDEX ix_telemetry_outbox_device ON telemetry_outbox(device_id, consumer, sampled_at, completed_at);
