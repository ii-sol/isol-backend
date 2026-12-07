CREATE TABLE IF NOT EXISTS allowance_monthly_occurrence (
    plan_id INT NOT NULL,
    due_date DATE NOT NULL,
    parent_id BIGINT NOT NULL,
    child_id BIGINT NOT NULL,
    amount_won INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempted BOOLEAN NOT NULL,
    updated_at BIGINT NOT NULL,
    receipt_id VARCHAR(64),
    paid_at VARCHAR(40),
    PRIMARY KEY (plan_id, due_date),
    INDEX allowance_monthly_occurrence_due (status, due_date),
    INDEX allowance_monthly_occurrence_child_date (child_id, due_date)
);
