-- Orders module: move invariants from code comments into the schema.

-- One line per SKU per order (the service merges duplicates before saving).
ALTER TABLE order_line ADD CONSTRAINT order_line_pk PRIMARY KEY (order_id, sku);
DROP INDEX order_line_order_idx; -- covered by the primary key prefix

-- Nothing filters by status alone; the expiry job uses the partial index from V4.
DROP INDEX orders_status_idx;

-- Orders reserved before V4 have no deadline yet. Using the default 15 minutes is intended: those
-- that are already older will be cancelled by the first run of the expiry job.
UPDATE orders
   SET payment_due_at = updated_at + INTERVAL '15 minutes'
 WHERE status = 'RESERVED' AND payment_due_at IS NULL;

-- A payment deadline exists exactly while the order is reserved.
ALTER TABLE orders ADD CONSTRAINT orders_payment_due_ck
    CHECK ((status = 'RESERVED') = (payment_due_at IS NOT NULL));

-- Orders cancelled before V4 were always cancelled by the customer but have no reason stored.
UPDATE orders SET status_reason = 'CUSTOMER_REQUEST' WHERE status = 'CANCELLED' AND status_reason IS NULL;

-- Rejected and cancelled orders always say why; others never carry a reason.
ALTER TABLE orders ADD CONSTRAINT orders_status_reason_ck
    CHECK ((status_reason IS NULL OR status_reason IN ('INSUFFICIENT_STOCK', 'CUSTOMER_REQUEST', 'PAYMENT_TIMEOUT'))
        AND (status IN ('REJECTED', 'CANCELLED')) = (status_reason IS NOT NULL));
