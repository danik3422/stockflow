# 0005. Analytics read model fed from Kafka

Date: 2026-12-04

## Status

Accepted

## Context

Forecasts and the dashboard need sales per product and day. The figures come from order status
changes, which the orders module already publishes to the `stockflow.orders` topic through the
outbox (ADR 0002).

Options for the analytics module to get them:

1. Query the `orders` and `order_line` tables directly. Couples analytics to another module's
   schema and recomputes aggregates on every read.
2. Listen to the in-process Spring event (`@ApplicationModuleListener`). Simple, but couples
   analytics to the orders module's Java types and keeps it inside the same process forever.
3. Consume the Kafka topic and keep a separate table of daily totals.

## Decision

Option 3. The analytics module consumes `stockflow.orders` with its own consumer group and keeps
`daily_sales (sku, day)`.

- **Contract is the JSON, not a class.** The module parses events into its own `OrderEvent`
  record and ignores unknown fields. `OrderEventContractTest` checks that it reads what the orders
  module writes.
- **Exactly-once effect on top of at-least-once delivery.** Kafka may redeliver an event (crash
  after the database commit, before the offset commit). An order reaches each status at most once,
  so `(order_id, status)` identifies an event. The projection inserts that pair into
  `analytics_processed_event` and updates the counters in the same transaction; a redelivered event
  hits the primary key and changes nothing.
- **Counters are updated in one statement** (`INSERT ... ON CONFLICT DO UPDATE SET x = x + ...`),
  so concurrent consumers cannot lose updates.
- **Poison events do not block the partition.** Failures are retried 3 times, 1 s apart, then the
  event goes to `stockflow.orders.analytics-dlt` with an error log. Malformed events (bad JSON,
  missing fields) skip the retries. Dead-lettered events can be replayed onto the main topic once
  the cause is fixed; deduplication makes that safe.
- **An unreachable database is not a poison event.** Connection failures and transient errors
  are retried with growing pauses (up to 1 min) without limit. The partition waits instead of
  emptying itself into the dead-letter topic, where the sales would be lost from the figures.
- The listener has its own container factory, so this error handling applies to it alone.
- **Days are local to the shop** (`stockflow.analytics.zone`, default `Europe/Warsaw`), taken from
  the event's `occurredAt`, not from when it was processed.
- A new consumer group starts from the oldest event. To rebuild, stop the consumer, run
  `TRUNCATE daily_sales, analytics_processed_event` (both: with the dedup rows left in place every
  replayed event would be skipped), and reset the group's offsets to the earliest. This is
  complete only while the topic still holds every event.

## Consequences

- Analytics is eventually consistent: an order appears in `daily_sales` shortly after commit.
- The module could become its own service by moving the code and the two tables.
- `analytics_processed_event` grows by one row per counted status change. It can be pruned of rows
  older than the topic's retention, since older events cannot be redelivered.
- Past the topic's retention the table is the source of truth for history and must be backed up
  like any other.
