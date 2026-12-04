-- Orders module: reserved orders must be paid before payment_due_at, otherwise they are cancelled.

ALTER TABLE orders RENAME COLUMN rejection_reason TO status_reason;
ALTER TABLE orders ADD COLUMN payment_due_at TIMESTAMPTZ;

-- The expiry job only looks at reserved orders, so a partial index keeps it small.
CREATE INDEX orders_payment_due_idx ON orders (payment_due_at) WHERE status = 'RESERVED';
