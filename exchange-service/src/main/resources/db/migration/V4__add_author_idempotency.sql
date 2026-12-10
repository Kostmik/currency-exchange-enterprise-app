CREATE TABLE author_idempotency (
    principal_id VARCHAR(200) NOT NULL,
    operation VARCHAR(80) NOT NULL,
    operation_key UUID NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('IN_PROGRESS', 'COMPLETED')),
    author_id UUID,
    response_name VARCHAR(200),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL DEFAULT (clock_timestamp() + INTERVAL '24 hours'),
    PRIMARY KEY (principal_id, operation, operation_key),
    CHECK ((state = 'IN_PROGRESS' AND author_id IS NULL AND response_name IS NULL)
        OR (state = 'COMPLETED' AND author_id IS NOT NULL AND response_name IS NOT NULL))
);

-- Снимок ответа сохраняется независимо от будущих изменений/удаления автора.
-- Истёкший ключ отклоняется с 410, не освобождается автоматически для нового эффекта.
CREATE INDEX idx_author_idempotency_expiry ON author_idempotency(expires_at);
