CREATE TABLE IF NOT EXISTS mission_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT,
    mission_id INT UNSIGNED NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    child_id BIGINT UNSIGNED NOT NULL,
    guardian_id BIGINT UNSIGNED NOT NULL,
    child_name VARCHAR(60) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    delivered_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    INDEX mission_outbox_ready (delivered_at, next_attempt_at, id),
    INDEX mission_outbox_target (mission_id, event_type, id),
    FOREIGN KEY (mission_id) REFERENCES mission (id)
);

CREATE TABLE IF NOT EXISTS mission_reward (
    mission_id INT UNSIGNED NOT NULL,
    parent_id BIGINT UNSIGNED NOT NULL,
    child_id BIGINT UNSIGNED NOT NULL,
    child_name VARCHAR(60) NOT NULL,
    amount_won INT UNSIGNED NOT NULL,
    status VARCHAR(16) NOT NULL,
    receipt_id VARCHAR(64) NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    approved_at DATETIME(6) NOT NULL,
    score_attempts INT NOT NULL DEFAULT 0,
    score_next_attempt_at DATETIME(6) NOT NULL,
    score_applied_at DATETIME(6) NULL,
    PRIMARY KEY (mission_id),
    INDEX mission_reward_ready (status, next_attempt_at, mission_id),
    INDEX mission_reward_score_ready (score_applied_at, score_next_attempt_at, mission_id),
    FOREIGN KEY (mission_id) REFERENCES mission (id),
    CHECK (status IN ('PENDING', 'FAILED', 'PAID', 'NOT_REQUIRED'))
);
