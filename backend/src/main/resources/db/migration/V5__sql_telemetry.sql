CREATE TABLE telemetry_latest (
    device_id varchar(36) NOT NULL PRIMARY KEY REFERENCES devices(id),
    sensor_ok bit NOT NULL, temperature_c float NULL, sampled_at bigint NOT NULL,
    received_at bigint NOT NULL, sample_id varchar(80) NULL, boot_id varchar(32) NULL, sample_sequence bigint NULL
);

CREATE TABLE telemetry_history (
    device_id varchar(36) NOT NULL REFERENCES devices(id),
    utc_minute bigint NOT NULL,
    sensor_ok bit NOT NULL, temperature_c float NOT NULL, sampled_at bigint NOT NULL,
    received_at bigint NOT NULL, sample_id varchar(80) NULL, boot_id varchar(32) NULL, sample_sequence bigint NULL,
    CONSTRAINT pk_telemetry_history PRIMARY KEY (device_id, utc_minute)
);
CREATE INDEX ix_telemetry_history_sampled_at ON telemetry_history(device_id, sampled_at);

ALTER TABLE devices ADD report_interval_seconds int NULL;
ALTER TABLE devices ADD telemetry_transport varchar(8) NULL;
ALTER TABLE devices ADD telemetry_network varchar(8) NULL;
