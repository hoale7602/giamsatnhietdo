CREATE TABLE telegram_recipients (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    bot_id BIGINT NOT NULL,
    chat_id BIGINT NOT NULL,
    chat_type VARCHAR(16) NOT NULL,
    title NVARCHAR(200) NOT NULL,
    name NVARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING','ACTIVE','DISABLED')),
    created_at BIGINT NOT NULL,
    approved_at BIGINT,
    last_error NVARCHAR(250),
    CONSTRAINT uq_telegram_chat UNIQUE (bot_id, chat_id)
);
CREATE TABLE telegram_registration_codes (
    hash VARCHAR(64) NOT NULL PRIMARY KEY,
    created_by VARCHAR(36) NOT NULL,
    expires_at BIGINT NOT NULL,
    used_at BIGINT,
    CONSTRAINT fk_telegram_code_creator FOREIGN KEY (created_by) REFERENCES user_accounts(id)
);
CREATE TABLE telegram_cursors (
    bot_id BIGINT NOT NULL PRIMARY KEY,
    next_update_id BIGINT NOT NULL
);
CREATE TABLE alert_rules (
    device_id VARCHAR(36) NOT NULL PRIMARY KEY,
    enabled BIT NOT NULL,
    threshold_c FLOAT NOT NULL,
    window_minutes INT NOT NULL CHECK (window_minutes BETWEEN 1 AND 60),
    revision BIGINT NOT NULL,
    CONSTRAINT fk_alert_rule_device FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE TABLE alert_rule_recipients (
    device_id VARCHAR(36) NOT NULL,
    recipient_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (device_id, recipient_id),
    CONSTRAINT fk_alert_recipient_rule FOREIGN KEY (device_id) REFERENCES alert_rules(device_id),
    CONSTRAINT fk_alert_recipient_chat FOREIGN KEY (recipient_id) REFERENCES telegram_recipients(id)
);
CREATE TABLE alert_episodes (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    device_id VARCHAR(36) NOT NULL,
    device_name NVARCHAR(100) NOT NULL,
    location NVARCHAR(120) NOT NULL,
    threshold_c FLOAT NOT NULL,
    window_minutes INT NOT NULL,
    started_at BIGINT NOT NULL,
    ended_at BIGINT,
    end_reason VARCHAR(32),
    CONSTRAINT fk_alert_episode_device FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE TABLE alert_states (
    device_id VARCHAR(36) NOT NULL PRIMARY KEY,
    active_episode_id VARCHAR(36),
    next_reminder_at BIGINT,
    CONSTRAINT fk_alert_state_device FOREIGN KEY (device_id) REFERENCES devices(id),
    CONSTRAINT fk_alert_state_episode FOREIGN KEY (active_episode_id) REFERENCES alert_episodes(id)
);
CREATE TABLE alert_events (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    event_key VARCHAR(150) NOT NULL UNIQUE,
    episode_id VARCHAR(36),
    device_id VARCHAR(36),
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('ALERT','REMINDER','RECOVERY','TEST')),
    occurred_at BIGINT NOT NULL,
    average_c FLOAT,
    message NVARCHAR(2000) NOT NULL,
    CONSTRAINT fk_alert_event_episode FOREIGN KEY (episode_id) REFERENCES alert_episodes(id),
    CONSTRAINT fk_alert_event_device FOREIGN KEY (device_id) REFERENCES devices(id)
);
CREATE INDEX ix_alert_event_history ON alert_events (occurred_at, id);
CREATE TABLE telegram_deliveries (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL,
    recipient_id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING','SENDING','SENT','FAILED','CANCELLED')),
    attempts INT NOT NULL,
    next_attempt_at BIGINT NOT NULL,
    lease_until BIGINT,
    sent_at BIGINT,
    message_id BIGINT,
    last_error NVARCHAR(250),
    CONSTRAINT uq_telegram_delivery UNIQUE (event_id, recipient_id),
    CONSTRAINT fk_telegram_delivery_event FOREIGN KEY (event_id) REFERENCES alert_events(id),
    CONSTRAINT fk_telegram_delivery_recipient FOREIGN KEY (recipient_id) REFERENCES telegram_recipients(id)
);
CREATE INDEX ix_telegram_delivery_due ON telegram_deliveries (status, next_attempt_at);
