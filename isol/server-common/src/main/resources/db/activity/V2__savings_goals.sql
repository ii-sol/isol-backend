CREATE TABLE IF NOT EXISTS savings_goal (
    id CHAR(36) PRIMARY KEY,
    child_id BIGINT NOT NULL,
    request_key CHAR(64) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    title VARCHAR(80) NOT NULL,
    target_won INT NOT NULL CHECK (target_won > 0),
    saved_won INT NOT NULL CHECK (saved_won >= 0),
    weekly_won INT NOT NULL CHECK (weekly_won >= 0),
    target_date DATE,
    shared BOOLEAN NOT NULL,
    archived BOOLEAN NOT NULL,
    revision INT NOT NULL,
    created_at BIGINT NOT NULL,
    UNIQUE (child_id, request_key),
    INDEX savings_goal_child (child_id, archived, created_at)
);

CREATE TABLE IF NOT EXISTS savings_goal_decision (
    id CHAR(36) PRIMARY KEY,
    goal_id CHAR(36) NOT NULL,
    request_key CHAR(64) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    choice VARCHAR(24) NOT NULL,
    price_won INT NOT NULL CHECK (price_won > 0),
    reason VARCHAR(240) NOT NULL,
    created_at BIGINT NOT NULL,
    UNIQUE (goal_id, request_key),
    FOREIGN KEY (goal_id) REFERENCES savings_goal (id)
);
