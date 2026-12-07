# Code conventions

Rules this codebase follows. New code should look like the code around it.

## Modules

- One top-level package per module: `dev.stockflow.<module>`.
- The base package is the module's public API: an interface (`Orders`, `Inventory`), records for
  data (`OrderView`, `StockLevel`), events and exceptions. Nothing else.
- Everything else lives in `<module>.internal` and is **package-private**: services, entities,
  repositories, controllers, jobs, configuration properties. The compiler enforces this, and
  `ModularityTests` enforces it again.
- Modules call each other only through the public interface or through events.

## Domain

- Aggregates guard their own invariants. Status changes go through methods on the aggregate
  (`order.pay(now)`), never through setters, and return the event that describes the change.
- Value objects validate in their constructor (`OrderLine`).
- Time comes from the injected `Clock`, never from `Instant.now()`, so tests can move it.
- Exceptions that reach the client are domain exceptions with client-friendly messages.
  `ApiExceptionHandler` maps them to RFC 9457 problem responses. Anything else becomes a generic
  500, so SQL and class names never leak.

## Persistence

- Flyway owns the schema (`ddl-auto: none`). Every invariant that matters is also a constraint.
- Never edit a migration that has been pushed: databases that already ran it will refuse to start
  (checksum mismatch). Fix things in a new migration.
- Constraint names: `<table>_<what>_ck|uk|pk`.
- Stock changes are single conditional UPDATEs in plain SQL (ADR 0003). An UPDATE that hits zero
  rows is either "not enough stock" (reserve) or a bug (`requireUpdated`).
- Order status changes lock the order row first (ADR 0004).

## Events and Kafka

- Modules publish events through the outbox (ADR 0002); never call `KafkaTemplate` from business code.
- A consumer owns its view of the message (`OrderEvent` in analytics), ignores unknown fields and
  has a contract test against the producer's type.
- Consumers are idempotent: record what was processed in the same transaction as the effect
  (ADR 0005). Kafka delivers at least once.
- A message that cannot be processed goes to a dead-letter topic with an error log; it must never
  block the partition.

## Security

- Who may call an endpoint is decided only in `SecurityConfiguration`. A new endpoint is refused
  until it gets a rule there, together with a case in `AccessControlIT`.
- Controllers check ownership, not roles: pass the caller's name to the module
  (`getOwn(id, customer)`); someone else's resource is "not found", never "forbidden".
- Anything a client chooses (idempotency keys, filters) is scoped to the caller.

## AI

- All model calls go through `LanguageModel` (no prompt templates, bounded concurrency).
- The model sees descriptions, not data. Describe a view or column with `COMMENT ON` in a migration:
  that text is what the model reads.
- A new view for questions goes into schema `ai`; the reader login can read it automatically, and
  `ReadOnlyQueryRunnerIT.everyViewTheModelSeesIsReadable` checks it.
- Model-written SQL is untrusted: it runs only through `SqlGuard` and `ReadOnlyQueryRunner`, never
  on the application's connection.
- Tests use `ScriptedChatModel`; accuracy is measured separately with `./mvnw verify -Peval`.

## Tests

- Unit tests (`*Test`) are for pure logic: aggregates, value objects, the state machine.
- Integration tests (`*IT`) extend `IntegrationTest`, use real PostgreSQL and Kafka, and isolate
  data with `givenProduct(...)` and unique idempotency keys instead of cleaning tables.
- Concurrency tests use a start gun (`CountDownLatch`), a `@Timeout`, and assert invariants
  (stock totals, journal counts) rather than one particular interleaving.
- Test names read as specifications: `cancellingPaidOrderReturnsStockAndJournalsRelease`.
- The build fails below 80% line coverage.
