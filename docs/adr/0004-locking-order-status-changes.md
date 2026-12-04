# ADR 0004: Lock the order row before changing stock

- Status: accepted
- Date: 2026-12-04

## Context

Several actors can change the same order at the same moment:

- the customer pays it;
- the payment-timeout job cancels it;
- a second app instance runs the same job.

The first version relied on optimistic locking (`@Version`). A race test
(`PaymentTimeoutIT.twoExpiryJobsAtOnceReleaseStockOnlyOnce`) showed the flaw: Hibernate checks the
version only when it flushes at commit, but the stock release is a plain SQL UPDATE that runs
earlier. Both transactions released the same reservation before either reached the version check.
The database rolled one back in the end, but only thanks to timing, and a guard in the inventory
module (`reserved >= :q`) turned it into an error.

## Decision

Every status change loads the order with `SELECT ... FOR UPDATE`
(`OrderRepository.findByIdForUpdate`) before doing anything else.

- The second actor waits for the first to commit, then reads the new status. The state machine
  refuses the transition (`CANCELLED → CANCELLED`, `PAID → CANCELLED` by the job), and stock is
  never touched twice.
- Locks are always taken in the same order: the order row first, then stock rows sorted by SKU.
  Placement inserts a new order row, which no one else can lock yet. So there is no lock cycle
  and no deadlock.
- `@Version` stays as a second line of defence. A conflict there maps to `409`.

## Consequences

- Concurrent changes to one order are serialized. That is cheap because they are rare and short.
- Reads (`GET /api/orders/{id}`) do not lock.
- Tests: `paymentRacingTheExpiryJobEndsPaidOrCancelledWithConsistentStock` (20 payments vs the job,
  repeated) and `twoExpiryJobsAtOnceReleaseStockOnlyOnce`.
