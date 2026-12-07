CREATE TABLE IF NOT EXISTS simulation_order_price_condition (
    preview_id CHAR(36) PRIMARY KEY,
    limit_price DECIMAL(26, 10) NOT NULL,
    FOREIGN KEY (preview_id) REFERENCES simulation_order_preview (id)
);
