-- 扩展独立建表，MySQL 8 / H2（MySQL 模式）。新装和已有库均执行一次。
CREATE TABLE IF NOT EXISTS wvp_event_record (
    record_id VARCHAR(36) PRIMARY KEY,
    owner_id INT NOT NULL,
    event_id VARCHAR(96) NOT NULL,
    event_type VARCHAR(48) NOT NULL,
    channel_id INT NOT NULL,
    event_ms BIGINT NOT NULL,
    pre_seconds INT NOT NULL,
    post_seconds INT NOT NULL,
    node_id VARCHAR(128) NOT NULL,
    file_path VARCHAR(1024) NOT NULL,
    created_ms BIGINT NOT NULL,
    check_ms BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    reason VARCHAR(48),
    duration_ms BIGINT,
    file_bytes BIGINT,
    CONSTRAINT uk_event_record_request UNIQUE (owner_id, channel_id, event_id)
);
CREATE INDEX idx_event_record_due ON wvp_event_record(status, check_ms);
CREATE INDEX idx_event_record_owner ON wvp_event_record(owner_id, created_ms);
