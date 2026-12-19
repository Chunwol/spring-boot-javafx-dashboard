ALTER TABLE help_requests ADD COLUMN student_no VARCHAR(20);
ALTER TABLE help_requests ADD COLUMN student_name VARCHAR(30);
CREATE INDEX idx_help_requests_student ON help_requests(student_no, created_at DESC);

CREATE TABLE help_request_screenshots (
    request_id BIGINT PRIMARY KEY REFERENCES help_requests(id) ON DELETE CASCADE,
    content_type VARCHAR(20) NOT NULL,
    data BLOB NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE TABLE teacher_panel_sessions (
    token_hash VARCHAR(64) PRIMARY KEY,
    group_id BIGINT NOT NULL,
    expires_at TIMESTAMP NOT NULL
);

ALTER TABLE classroom_groups ADD COLUMN screen_locked BOOLEAN NOT NULL DEFAULT 0;
ALTER TABLE classroom_groups ADD COLUMN screen_lock_message VARCHAR(200);
ALTER TABLE classroom_groups ADD COLUMN notice_id BIGINT;
ALTER TABLE classroom_groups ADD COLUMN notice_text VARCHAR(500);
ALTER TABLE classroom_groups ADD COLUMN notice_expires_at TIMESTAMP;
