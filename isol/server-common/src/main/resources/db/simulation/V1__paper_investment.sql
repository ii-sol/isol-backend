CREATE TABLE IF NOT EXISTS simulation_account (
    child_id BIGINT PRIMARY KEY
);

CREATE TABLE IF NOT EXISTS simulation_balance (
    child_id BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    available DECIMAL(22, 2) NOT NULL CHECK (available >= 0),
    PRIMARY KEY (child_id, currency),
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);

CREATE TABLE IF NOT EXISTS simulation_position (
    child_id BIGINT NOT NULL,
    instrument_id VARCHAR(64) NOT NULL,
    instrument_name VARCHAR(255) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    quantity BIGINT NOT NULL CHECK (quantity >= 0),
    average_price DECIMAL(26, 10) NOT NULL,
    PRIMARY KEY (child_id, instrument_id),
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);

CREATE TABLE IF NOT EXISTS simulation_fx_quote (
    id CHAR(36) PRIMARY KEY,
    child_id BIGINT NOT NULL,
    from_currency VARCHAR(3) NOT NULL,
    to_currency VARCHAR(3) NOT NULL,
    from_amount DECIMAL(22, 2) NOT NULL,
    to_amount DECIMAL(22, 2) NOT NULL,
    fx_rate DECIMAL(26, 10) NOT NULL,
    rate_date DATE NOT NULL,
    expires_at BIGINT NOT NULL,
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);

CREATE TABLE IF NOT EXISTS simulation_exchange (
    id CHAR(36) PRIMARY KEY,
    child_id BIGINT NOT NULL,
    quote_id CHAR(36) NOT NULL UNIQUE,
    created_at BIGINT NOT NULL,
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id),
    FOREIGN KEY (quote_id) REFERENCES simulation_fx_quote (id)
);

CREATE TABLE IF NOT EXISTS simulation_order_preview (
    id CHAR(36) PRIMARY KEY,
    child_id BIGINT NOT NULL,
    instrument_id VARCHAR(64) NOT NULL,
    instrument_name VARCHAR(255) NOT NULL,
    side VARCHAR(4) NOT NULL,
    quantity BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    price DECIMAL(26, 10) NOT NULL,
    total DECIMAL(22, 2) NOT NULL,
    expires_at BIGINT NOT NULL,
    approval_required BOOLEAN NOT NULL,
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);

CREATE TABLE IF NOT EXISTS simulation_order (
    id CHAR(36) PRIMARY KEY,
    child_id BIGINT NOT NULL,
    preview_id CHAR(36) NOT NULL UNIQUE,
    parent_id BIGINT,
    instrument_id VARCHAR(64) NOT NULL,
    instrument_name VARCHAR(255) NOT NULL,
    side VARCHAR(4) NOT NULL,
    quantity BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL,
    price DECIMAL(26, 10) NOT NULL,
    total DECIMAL(22, 2) NOT NULL,
    status VARCHAR(24) NOT NULL,
    created_at BIGINT NOT NULL,
    filled_at BIGINT,
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id),
    FOREIGN KEY (preview_id) REFERENCES simulation_order_preview (id)
);

CREATE TABLE IF NOT EXISTS simulation_idempotency (
    child_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    operation VARCHAR(24) NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    fingerprint VARCHAR(90) NOT NULL,
    result_json TEXT NOT NULL,
    PRIMARY KEY (child_id, actor_id, operation, request_key),
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);

CREATE TABLE IF NOT EXISTS simulation_journal_entry (
    child_id BIGINT NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    event_id VARCHAR(36) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    amount_delta DECIMAL(22, 2) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (child_id, event_type, event_id, currency),
    FOREIGN KEY (child_id) REFERENCES simulation_account (child_id)
);
