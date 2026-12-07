CREATE TABLE IF NOT EXISTS loan_servicing (
    loan_id INT NOT NULL,
    parent_id BIGINT NOT NULL,
    child_id BIGINT NOT NULL,
    principal_won INT NOT NULL,
    term_months INT NOT NULL,
    annual_rate DECIMAL(9,6) NOT NULL,
    status VARCHAR(16) NOT NULL,
    funded_at BIGINT NULL,
    funding_receipt_id VARCHAR(128) NULL,
    PRIMARY KEY (loan_id),
    INDEX loan_servicing_child_date_idx (child_id, funded_at)
);

CREATE TABLE IF NOT EXISTS loan_installment (
    loan_id INT NOT NULL,
    installment_no INT NOT NULL,
    due_date DATE NOT NULL,
    principal_won INT NOT NULL,
    interest_won INT NOT NULL,
    principal_paid_won INT NOT NULL DEFAULT 0,
    interest_paid_won INT NOT NULL DEFAULT 0,
    PRIMARY KEY (loan_id, installment_no),
    FOREIGN KEY (loan_id) REFERENCES loan_servicing (loan_id)
);

CREATE TABLE IF NOT EXISTS loan_repayment (
    id CHAR(36) NOT NULL,
    loan_id INT NOT NULL,
    installment_no INT NOT NULL,
    request_key CHAR(64) NOT NULL,
    amount_won INT NOT NULL,
    principal_won INT NOT NULL,
    interest_won INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    occurred_at BIGINT NULL,
    account_receipt_id VARCHAR(128) NULL,
    PRIMARY KEY (id),
    UNIQUE (loan_id, request_key),
    INDEX loan_repayment_date_idx (loan_id, status, occurred_at),
    FOREIGN KEY (loan_id, installment_no) REFERENCES loan_installment (loan_id, installment_no)
);
