-- Inventory module: reorder point per product and an append-only journal of stock changes.

ALTER TABLE stock_item
    ADD COLUMN reorder_point INT NOT NULL DEFAULT 0,
    ADD CONSTRAINT stock_reorder_point_non_negative CHECK (reorder_point >= 0);

CREATE TABLE stock_movement
(
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku         VARCHAR(64) NOT NULL REFERENCES stock_item (sku),
    type        VARCHAR(20) NOT NULL,
    quantity    INT         NOT NULL,
    -- No foreign key: orders belong to another module and may live in another database later.
    order_id    UUID,
    occurred_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT stock_movement_type_ck CHECK (type IN ('RECEIVED', 'RESERVED', 'RELEASED', 'SHIPPED')),
    CONSTRAINT stock_movement_quantity_ck CHECK (quantity > 0)
);

CREATE INDEX stock_movement_sku_time_idx ON stock_movement (sku, occurred_at);
