# ADR 0003: Oversell protection with an atomic conditional UPDATE

- Status: accepted
- Date: 2026-11-04

## Context

When many customers buy the last units at the same moment, a read-then-write check
(`if (available >= qty) save(available - qty)`) lets several requests see the same stock and
sell more than exists.

## Decision

Reserve stock with one SQL statement per order line:

```sql
UPDATE stock_item
   SET available = available - :q, reserved = reserved + :q
 WHERE sku = :sku AND available >= :q
```

PostgreSQL takes a row lock, re-checks the `WHERE` clause against the latest committed row, and
reports 0 updated rows if the stock is gone. Additional safeguards:

- `CHECK (available >= 0 AND reserved >= 0)` on the table, so even a buggy query cannot oversell.
- Multi-line orders reserve lines in SKU order, so concurrent orders lock rows in the same order
  and cannot deadlock. If any line fails, lines reserved so far are released in the same
  transaction (all or nothing).
- The order row, the reservation and the outbox event commit in one transaction.

## Alternatives considered

| Option | Why not |
| --- | --- |
| Optimistic locking (`@Version`) on stock | Correct, but under contention most requests fail and need retries |
| `SELECT ... FOR UPDATE` then update | Correct, but two round trips while holding the lock |
| Redis counter | Second source of truth that must be kept in sync with the database |

## Verification

`ConcurrentOrdersIT`: 50 parallel HTTP orders for the last 10 units, repeated 3 times. Exactly 10
get `201`, 40 get `409`, and stock ends at `available = 0, reserved = 10`. If the `available >= :q`
guard is removed, the test fails.
