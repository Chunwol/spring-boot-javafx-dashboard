ALTER TABLE classroom_groups ADD COLUMN internet_lockdown_enabled BOOLEAN NOT NULL DEFAULT 0;
ALTER TABLE pc_master ADD COLUMN exam_lockdown_state VARCHAR(30);
ALTER TABLE pc_master ADD COLUMN exam_lockdown_detail VARCHAR(255);

CREATE TABLE exam_policy (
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
