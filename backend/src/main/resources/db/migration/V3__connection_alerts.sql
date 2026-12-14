CREATE TABLE connection_alert_episodes (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    device_id VARCHAR(36) NOT NULL,
    device_name NVARCHAR(100) NOT NULL,
    location NVARCHAR(120) NOT NULL,
    started_at BIGINT NOT NULL,
    rule_revision BIGINT NOT NULL,
    last_seen_at BIGINT,
    ended_at BIGINT,
    end_reason VARCHAR(32),
    CONSTRAINT fk_connection_episode_device FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE TABLE connection_alert_rules (
    device_id VARCHAR(36) NOT NULL PRIMARY KEY,
    enabled BIT NOT NULL,
    timeout_seconds INT NOT NULL CHECK (timeout_seconds BETWEEN 15 AND 3600),
    revision BIGINT NOT NULL,
    monitoring_since BIGINT NOT NULL,
    active_episode_id VARCHAR(36),
    CONSTRAINT fk_connection_rule_device FOREIGN KEY (device_id) REFERENCES devices(id),
    CONSTRAINT fk_connection_rule_episode FOREIGN KEY (active_episode_id) REFERENCES connection_alert_episodes(id)
);
CREATE TABLE connection_alert_recipients (
    device_id VARCHAR(36) NOT NULL,
    recipient_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (device_id, recipient_id),
    CONSTRAINT fk_connection_recipient_rule FOREIGN KEY (device_id) REFERENCES connection_alert_rules(device_id),
    CONSTRAINT fk_connection_recipient_chat FOREIGN KEY (recipient_id) REFERENCES telegram_recipients(id)
);
ALTER TABLE alert_events ADD category VARCHAR(16) NOT NULL DEFAULT 'TEMPERATURE';
ALTER TABLE alert_events ADD connection_episode_id VARCHAR(36);
ALTER TABLE alert_events ADD CONSTRAINT fk_alert_connection_episode FOREIGN KEY (connection_episode_id) REFERENCES connection_alert_episodes(id);
CREATE INDEX ix_alert_connection_episode ON alert_events (connection_episode_id, kind);
