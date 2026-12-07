CREATE TABLE IF NOT EXISTS isol_account_transfer (
    id CHAR(36) PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    operation VARCHAR(16) NOT NULL,
    request_key CHAR(64) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    receiver_name VARCHAR(255),
    amount_won INT,
    sender_balance_won INT,
    created_at BIGINT,
    UNIQUE (actor_id, operation, request_key)
);

CREATE TABLE IF NOT EXISTS isol_account_transfer_entry (
    transfer_id CHAR(36) NOT NULL,
    account_id INT NOT NULL,
    amount_delta_won INT NOT NULL,
    balance_after_won INT NOT NULL CHECK (balance_after_won >= 0),
    PRIMARY KEY (transfer_id, account_id),
    FOREIGN KEY (transfer_id) REFERENCES isol_account_transfer (id)
);
