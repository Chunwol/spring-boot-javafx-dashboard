CREATE TABLE IF NOT EXISTS help_requests (
    id BIGSERIAL PRIMARY KEY,
    mac_address VARCHAR(50) NOT NULL,
    pc_name VARCHAR(255),
    ip_address VARCHAR(64),
    group_id BIGINT,
    group_name VARCHAR(100),
    source VARCHAR(10) NOT NULL,
    category VARCHAR(20) NOT NULL,
    fault_code VARCHAR(40),
    fingerprint VARCHAR(200),
    message VARCHAR(1000) NOT NULL,
    status VARCHAR(10) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMP NOT NULL,
    resolved_at TIMESTAMP,
    resolved_by VARCHAR(100),
    reply VARCHAR(1000),
    replied_by VARCHAR(100),
    replied_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_help_requests_status_created ON help_requests(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_help_requests_group_status ON help_requests(group_id, status);
CREATE INDEX IF NOT EXISTS idx_help_requests_mac_fingerprint ON help_requests(mac_address, fingerprint);
