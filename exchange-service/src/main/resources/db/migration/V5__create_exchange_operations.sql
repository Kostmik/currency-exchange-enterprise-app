CREATE TABLE exchange_operations (
    id UUID PRIMARY KEY,
    principal_id VARCHAR(200) NOT NULL,
    from_currency CHAR(3) NOT NULL,
    to_currency CHAR(3) NOT NULL,
    amount NUMERIC(14, 2) NOT NULL CHECK (amount > 0),
    exchange_rate NUMERIC(20, 12) NOT NULL CHECK (exchange_rate > 0),
    exchanged_amount NUMERIC(14, 2) NOT NULL CHECK (exchanged_amount >= 0),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE exchange_idempotency (
    principal_id VARCHAR(200) NOT NULL,
    operation VARCHAR(80) NOT NULL,
    operation_key UUID NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    state VARCHAR(20) NOT NULL CHECK (state IN ('IN_PROGRESS', 'COMPLETED')),
    exchange_id UUID,
    from_currency CHAR(3),
    to_currency CHAR(3),
    amount NUMERIC(14, 2),
    exchange_rate NUMERIC(20, 12),
    exchanged_amount NUMERIC(14, 2),
    created_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (clock_timestamp() + INTERVAL '24 hours'),
    PRIMARY KEY (principal_id, operation, operation_key),
    FOREIGN KEY (exchange_id) REFERENCES exchange_operations(id)
);
