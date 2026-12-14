ALTER TABLE devices ADD reception_interrupted_at BIGINT NULL;
ALTER TABLE devices ADD recovery_started_at BIGINT NULL;
ALTER TABLE devices ADD recovery_sampled_at BIGINT NULL;
ALTER TABLE devices ADD recovery_sample_id VARCHAR(64) NULL;
