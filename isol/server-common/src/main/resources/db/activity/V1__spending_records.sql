CREATE TABLE IF NOT EXISTS activity_spending (
    id CHAR(36) PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    spending_date DATE NOT NULL,
    amount_won INTEGER NOT NULL CHECK (amount_won > 0),
    note VARCHAR(160) NOT NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (subject_id, request_key),
    INDEX activity_spending_subject_date (subject_id, spending_date)
);
