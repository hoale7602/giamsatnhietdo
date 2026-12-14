ALTER TABLE devices ADD last_sampled_at BIGINT NULL;
ALTER TABLE devices ADD last_sample_id VARCHAR(64) NULL;

-- Metadata only. Temperatures remain in Firebase, not SQL Server.
CREATE TABLE telemetry_receipts (
    device_id VARCHAR(36) NOT NULL,
    sample_id VARCHAR(64) NOT NULL,
    sampled_at BIGINT NOT NULL,
    received_at BIGINT NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    completed BIT NOT NULL,
    accepted_live BIT NOT NULL,
    PRIMARY KEY (device_id, sample_id),
    CONSTRAINT fk_telemetry_receipt_device FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE INDEX ix_telemetry_receipt_received ON telemetry_receipts(received_at);
