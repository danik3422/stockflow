-- AI module: what natural-language questions may read, and nothing more.
--
-- The model only ever sees the views in schema "ai" (their columns and the comments below), and
-- generated SQL runs as role stockflow_ai_reader, which can read these views and nothing else.
-- Columns that are internal (idempotency keys, request hashes, versions) are left out.

CREATE SCHEMA ai;

CREATE VIEW ai.products AS
SELECT sku, name, available, reserved, reorder_point
  FROM stock_item;
COMMENT ON VIEW ai.products IS 'Products and their current stock. One row per product.';
COMMENT ON COLUMN ai.products.available IS 'Units that can be sold now';
COMMENT ON COLUMN ai.products.reserved IS 'Units held for reserved or paid orders, not yet shipped';
COMMENT ON COLUMN ai.products.reorder_point IS 'The product counts as low stock when available <= reorder_point';

CREATE VIEW ai.orders AS
SELECT id, status, status_reason, payment_due_at, created_at, updated_at
  FROM orders;
COMMENT ON VIEW ai.orders IS 'Customer orders. One row per order.';
COMMENT ON COLUMN ai.orders.status IS 'NEW, RESERVED (waiting for payment), REJECTED (not enough stock), PAID, SHIPPED or CANCELLED';
COMMENT ON COLUMN ai.orders.status_reason IS 'Why REJECTED or CANCELLED: INSUFFICIENT_STOCK, CUSTOMER_REQUEST or PAYMENT_TIMEOUT; NULL otherwise';
COMMENT ON COLUMN ai.orders.payment_due_at IS 'Deadline to pay a RESERVED order; NULL in other statuses';
COMMENT ON COLUMN ai.orders.created_at IS 'When the order was placed';

CREATE VIEW ai.order_lines AS
SELECT order_id, sku, quantity
  FROM order_line;
COMMENT ON VIEW ai.order_lines IS 'Products in each order. Join to ai.orders on order_id and to ai.products on sku.';

CREATE VIEW ai.daily_sales AS
SELECT sku, day, units_ordered, units_rejected, units_cancelled, units_shipped
  FROM daily_sales;
COMMENT ON VIEW ai.daily_sales IS 'Sales per product per day (shop time zone). Days without activity have no row. Best source for sales over time.';
COMMENT ON COLUMN ai.daily_sales.units_ordered IS 'Units in orders placed that day that reserved stock';
COMMENT ON COLUMN ai.daily_sales.units_rejected IS 'Units customers wanted that day but could not get (out of stock)';
COMMENT ON COLUMN ai.daily_sales.units_cancelled IS 'Units of orders cancelled that day';
COMMENT ON COLUMN ai.daily_sales.units_shipped IS 'Units shipped that day';

CREATE VIEW ai.stock_movements AS
SELECT id, sku, type, quantity, order_id, occurred_at
  FROM stock_movement;
COMMENT ON VIEW ai.stock_movements IS 'Journal of every stock change, oldest first by id.';
COMMENT ON COLUMN ai.stock_movements.type IS 'RECEIVED (supplier delivery), RESERVED, RELEASED (reservation cancelled) or SHIPPED';

-- Roles are shared by all databases on the server, so create it only once.
DO
$$
    BEGIN
        IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'stockflow_ai_reader') THEN
            CREATE ROLE stockflow_ai_reader NOLOGIN;
        END IF;
    END
$$;

GRANT USAGE ON SCHEMA ai TO stockflow_ai_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA ai TO stockflow_ai_reader;
-- The application switches to this role (SET LOCAL ROLE) for the duration of one question.
GRANT stockflow_ai_reader TO CURRENT_USER;

CREATE TABLE ai_question
(
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    asked_at    TIMESTAMPTZ   NOT NULL,
    question    VARCHAR(500)  NOT NULL,
    generated_sql TEXT,
    outcome     VARCHAR(20)   NOT NULL,
    detail      VARCHAR(1000),
    row_count   INT,
    duration_ms BIGINT        NOT NULL,
    CONSTRAINT ai_question_outcome_ck CHECK (outcome IN ('ANSWERED', 'REJECTED', 'FAILED'))
);
COMMENT ON TABLE ai_question IS 'Audit log: every question, the SQL it produced and what happened.';
