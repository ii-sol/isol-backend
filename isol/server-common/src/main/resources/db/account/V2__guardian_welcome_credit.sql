CREATE TABLE IF NOT EXISTS isol_guardian_welcome_credit (
    guardian_id BIGINT PRIMARY KEY,
    account_id INT NOT NULL UNIQUE,
    amount_won INT NOT NULL CHECK (amount_won > 0),
    balance_after_won INT NOT NULL,
    credited_at DATETIME(6) NOT NULL,
    CHECK (balance_after_won >= amount_won)
);
