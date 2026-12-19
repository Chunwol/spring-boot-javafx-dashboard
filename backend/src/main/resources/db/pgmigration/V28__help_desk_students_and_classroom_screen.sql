ALTER TABLE help_requests ADD COLUMN IF NOT EXISTS student_no VARCHAR(20);
ALTER TABLE help_requests ADD COLUMN IF NOT EXISTS student_name VARCHAR(30);
CREATE INDEX IF NOT EXISTS idx_help_requests_student ON help_requests(student_no, created_at DESC);

CREATE TABLE IF NOT EXISTS help_request_screenshots (
    request_id BIGINT PRIMARY KEY REFERENCES help_requests(id) ON DELETE CASCADE,
    content_type VARCHAR(20) NOT NULL,
    data BYTEA NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE TABLE IF NOT EXISTS teacher_panel_sessions (
    token_hash VARCHAR(64) PRIMARY KEY,
    group_id BIGINT NOT NULL,
    expires_at TIMESTAMP NOT NULL
);

ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS screen_locked BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS screen_lock_message VARCHAR(200);
ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS notice_id BIGINT;
ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS notice_text VARCHAR(500);
ALTER TABLE classroom_groups ADD COLUMN IF NOT EXISTS notice_expires_at TIMESTAMP;
