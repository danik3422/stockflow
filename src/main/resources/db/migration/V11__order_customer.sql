-- Every order belongs to the customer who placed it (the caller's username). Orders placed before
-- there was a login belong to nobody who can sign in.
ALTER TABLE orders ADD COLUMN customer VARCHAR(100);
UPDATE orders SET customer = '(before sign-in)';
ALTER TABLE orders ALTER COLUMN customer SET NOT NULL;

-- Idempotency keys are chosen by clients, so they are unique per customer: two customers using the
-- same key place two orders, and nobody gets another customer's order back by guessing a key.
ALTER TABLE orders DROP CONSTRAINT orders_idempotency_key_uk;
ALTER TABLE orders ADD CONSTRAINT orders_customer_idempotency_key_uk UNIQUE (customer, idempotency_key);
