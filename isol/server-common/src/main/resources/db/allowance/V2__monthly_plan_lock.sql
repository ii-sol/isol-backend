CREATE TABLE IF NOT EXISTS allowance_monthly_plan_lock (
    parent_id BIGINT NOT NULL,
    child_id BIGINT NOT NULL,
    PRIMARY KEY (parent_id, child_id)
);
