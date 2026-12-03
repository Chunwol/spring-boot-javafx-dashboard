ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS ai_activity_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS ai_activity_events (
    id BIGSERIAL PRIMARY KEY,
    event_key VARCHAR(160) NOT NULL UNIQUE,
    mac_address VARCHAR(50) NOT NULL,
    group_id BIGINT,
    event_type VARCHAR(40) NOT NULL,
    observed_at TIMESTAMP NOT NULL,
    hostname VARCHAR(255),
    process_name VARCHAR(255),
    domain VARCHAR(255),
    search_term VARCHAR(500),
    lock_active BOOLEAN NOT NULL DEFAULT TRUE,
    release_requested_by VARCHAR(100),
    release_requested_at TIMESTAMP,
    agent_released_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_ai_activity_group_observed ON ai_activity_events(group_id, observed_at DESC);
CREATE INDEX IF NOT EXISTS idx_ai_activity_mac_lock ON ai_activity_events(mac_address, lock_active);
