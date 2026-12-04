CREATE TABLE stock_item
(
    sku       VARCHAR(64) PRIMARY KEY,
    name      VARCHAR(255) NOT NULL,
    available INT          NOT NULL,
    reserved  INT          NOT NULL DEFAULT 0,
    version   BIGINT       NOT NULL DEFAULT 0,
    -- Last line of defence against overselling: even a buggy UPDATE cannot go below zero.
    CONSTRAINT stock_non_negative CHECK (available >= 0 AND reserved >= 0)
);

CREATE TABLE orders
(
    id               UUID PRIMARY KEY,
    idempotency_key  VARCHAR(100) NOT NULL,
    request_hash     CHAR(64)     NOT NULL,
    status           VARCHAR(20)  NOT NULL,
    rejection_reason VARCHAR(100),
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    version          BIGINT       NOT NULL,
    CONSTRAINT orders_idempotency_key_uk UNIQUE (idempotency_key),
    CONSTRAINT orders_status_ck CHECK (status IN ('NEW', 'RESERVED', 'REJECTED', 'PAID', 'SHIPPED', 'CANCELLED'))
);

CREATE INDEX orders_status_idx ON orders (status);

CREATE TABLE order_line
(
    order_id UUID        NOT NULL REFERENCES orders (id),
    sku      VARCHAR(64) NOT NULL,
    quantity INT         NOT NULL CHECK (quantity > 0)
);

CREATE INDEX order_line_order_idx ON order_line (order_id);
