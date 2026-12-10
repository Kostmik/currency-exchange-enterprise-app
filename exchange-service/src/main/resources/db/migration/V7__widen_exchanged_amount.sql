ALTER TABLE exchange_operations ALTER COLUMN exchanged_amount TYPE NUMERIC(22, 2);
ALTER TABLE exchange_idempotency ALTER COLUMN exchanged_amount TYPE NUMERIC(22, 2);
