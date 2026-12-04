-- Analytics module: daily sales per product, built from order events on the stockflow.orders topic.
-- A read model: it can always be rebuilt by replaying the topic, so it has no foreign keys.

CREATE TABLE daily_sales
(
    sku             VARCHAR(64) NOT NULL,
    day             DATE        NOT NULL,
    -- Units in orders that reserved stock (accepted demand).
    units_ordered   INT         NOT NULL DEFAULT 0,
    -- Units in orders rejected for lack of stock (demand we could not serve).
    units_rejected  INT         NOT NULL DEFAULT 0,
    units_cancelled INT         NOT NULL DEFAULT 0,
    units_shipped   INT         NOT NULL DEFAULT 0,
    CONSTRAINT daily_sales_pk PRIMARY KEY (sku, day),
    CONSTRAINT daily_sales_units_ck CHECK (units_ordered >= 0 AND units_rejected >= 0
        AND units_cancelled >= 0 AND units_shipped >= 0)
);

-- Kafka delivers at least once. An order reaches each status at most once, so (order, status)
-- identifies an event; a redelivered event finds its row here and is skipped.
CREATE TABLE analytics_processed_event
(
    order_id     UUID        NOT NULL,
    status       VARCHAR(16) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT analytics_processed_event_pk PRIMARY KEY (order_id, status)
);
