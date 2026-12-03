ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS internet_lockdown_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE pc_master ADD COLUMN IF NOT EXISTS exam_lockdown_state VARCHAR(30);
ALTER TABLE pc_master ADD COLUMN IF NOT EXISTS exam_lockdown_detail VARCHAR(255);

CREATE TABLE IF NOT EXISTS exam_policy (
    id BIGINT PRIMARY KEY,
    blocked_domains TEXT NOT NULL,
    blocked_processes TEXT NOT NULL,
    allowed_addresses TEXT NOT NULL,
    warning_title VARCHAR(60) NOT NULL,
    warning_message VARCHAR(300) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    updated_by VARCHAR(100),
    updated_at TIMESTAMP
);
