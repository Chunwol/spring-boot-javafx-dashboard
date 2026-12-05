CREATE TABLE IF NOT EXISTS teacher_panel_settings (
    id BIGINT PRIMARY KEY,
    password_hash VARCHAR(100) NOT NULL,
    updated_by VARCHAR(100),
    updated_at TIMESTAMP
);
