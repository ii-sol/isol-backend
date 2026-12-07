CREATE TABLE IF NOT EXISTS allowance_request_key (
    child_id BIGINT NOT NULL,
    request_key VARCHAR(64) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    request_id INTEGER,
    PRIMARY KEY (child_id, request_key)
);
