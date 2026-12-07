# StockFlow

Order and inventory system for an online shop, with AI analytics on top.

**The core guarantee:** StockFlow never sells more than is in the warehouse, even when 50 customers
press "buy" on the last 10 units at the same moment. This is proven by an integration test against
real PostgreSQL and Kafka on every build.

![CI](https://github.com/danik3422/stockflow/actions/workflows/ci.yml/badge.svg)

## Tech stack

Java 21 · Spring Boot 4.1 · Spring Modulith 2.1 · Spring Security 7 (JWT) · PostgreSQL 18 · Kafka 4.4 · Flyway ·
Spring AI 2.1 + Ollama · JSqlParser · Testcontainers · GitHub Actions. Planned: React admin,
AWS + Terraform.

## Architecture

A modular monolith ([ADR 0001](docs/adr/0001-modular-monolith.md)): one deployable app, with module
boundaries enforced by Spring Modulith at build time.

```mermaid
flowchart LR
    client[Client / React admin] -->|"POST /api/orders<br/>Idempotency-Key"| orders
    subgraph app[StockFlow - one Spring Boot app]
        orders[orders module<br/>state machine, idempotency]
        inventory[inventory module<br/>atomic reservations]
        orders -->|"tryReserve()"| inventory
        ai[ai module<br/>questions → SQL]
    end
    ai -->|"read-only login,<br/>ai.* views only"| db
    ai -.-> llm[Ollama]
    orders -->|same transaction| db[(PostgreSQL<br/>orders, stock_item,<br/>event_publication = outbox)]
    inventory --> db
    db -.->|after commit| kafka[[Kafka<br/>stockflow.orders]]
    kafka -.->|"consumer group,<br/>deduplicated"| analytics[analytics module<br/>daily sales]
    analytics --> db
```

### Key design decisions

| Problem | Solution | Where |
| --- | --- | --- |
| Overselling under concurrency | One `UPDATE ... WHERE available >= :q` per line + `CHECK (available >= 0)` | [ADR 0003](docs/adr/0003-oversell-protection.md), [StockRepository](src/main/java/dev/stockflow/inventory/internal/StockRepository.java) |
| Lost or phantom events (dual write) | Transactional outbox via Spring Modulith event registry → Kafka | [ADR 0002](docs/adr/0002-transactional-outbox.md), [OrderStatusChanged](src/main/java/dev/stockflow/orders/OrderStatusChanged.java) |
| Client retries create duplicate orders | `Idempotency-Key` header, unique index, request hash check | [OrderService](src/main/java/dev/stockflow/orders/internal/OrderService.java) |
| Invalid status changes | Explicit state machine, illegal transitions → `409` | [OrderStatus](src/main/java/dev/stockflow/orders/OrderStatus.java) |
| Payment and timeout job racing on one order | Order row locked before stock is touched | [ADR 0004](docs/adr/0004-locking-order-status-changes.md) |
| Kafka redelivers events | Consumer records `(order, status)` in the same transaction as the counters; duplicates change nothing, bad events go to a dead-letter topic | [ADR 0005](docs/adr/0005-analytics-read-model-from-kafka.md) |
| Model-written SQL against production data | Separate read-only DB login on its own pool, parser + fail-closed token check, timeouts, size limits, audit log | [ADR 0006](docs/adr/0006-guardrails-for-generated-sql.md) |
| Anyone could pay, ship or cancel any order | Short-lived JWT per caller, one rule per endpoint (fail closed), customers see only their own orders | [ADR 0007](docs/adr/0007-authentication-and-roles.md), [SecurityConfiguration](src/main/java/dev/stockflow/security/internal/SecurityConfiguration.java) |
| Deadlocks on multi-line orders | Lines reserved in SKU order, all or nothing | [InventoryService](src/main/java/dev/stockflow/inventory/internal/InventoryService.java) |

### Order state machine

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> RESERVED: stock reserved
    NEW --> REJECTED: not enough stock
    RESERVED --> PAID
    RESERVED --> CANCELLED: stock released
    PAID --> SHIPPED: stock leaves warehouse
    PAID --> CANCELLED: stock released
    REJECTED --> [*]
    SHIPPED --> [*]
    CANCELLED --> [*]
```

## Run locally

Requirements: JDK 21 and Docker.

```bash
docker compose up -d          # PostgreSQL + Kafka (add --profile ai for Ollama)
SPRING_PROFILES_ACTIVE=demo ./mvnw spring-boot:run
```

The `demo` profile adds the demo sign-ins (below) and a few months of sales history. Without it
there are no users, and every API call answers `401`.

Or start the app with throwaway containers and no compose file:

```bash
./mvnw spring-boot:test-run   # runs TestStockflowApplication with Testcontainers and the demo profile
```

### Try it

Every call needs a token. Demo sign-ins (password = username):

| User | Role | May |
| --- | --- | --- |
| `customer` | CUSTOMER | browse stock, place orders, see and cancel **own** orders |
| `staff` | STAFF | stock changes, stock journal, ship, see and cancel any order |
| `manager` | MANAGER + STAFF | the above, plus sales analytics, questions about the data, actuator |
| `payments` | PAYMENTS | mark orders paid (stands in for the payment provider's callback) |

Open http://localhost:8080: it redirects to Swagger UI. Get a token from `POST /api/auth/token`
(the lock icon on that endpoint takes a username and password), then paste it into **Authorize**.
Or use curl:

```bash
token() { curl -s -u "$1:$1" -X POST localhost:8080/api/auth/token | jq -r .access_token; }
STAFF=$(token staff); CUSTOMER=$(token customer); PAYMENTS=$(token payments)

# add a product with 10 units
curl -s localhost:8080/api/inventory -H "Authorization: Bearer $STAFF" -H 'Content-Type: application/json' \
  -d '{"sku":"PALLET-EU","name":"Euro pallet","quantity":10,"reorderPoint":2}'

# place an order (repeat the same command: you get the same order back, stock is reserved once)
curl -si localhost:8080/api/orders -H "Authorization: Bearer $CUSTOMER" -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 7f9c1a2e-demo' \
  -d '{"lines":[{"sku":"PALLET-EU","quantity":3}]}'

# move it through the lifecycle
curl -s -X POST localhost:8080/api/orders/{id}/pay -H "Authorization: Bearer $PAYMENTS"
curl -s -X POST localhost:8080/api/orders/{id}/ship -H "Authorization: Bearer $STAFF"
```

| Endpoint | Who | Result |
| --- | --- | --- |
| `POST /api/auth/token` | anyone with a sign-in (HTTP Basic) | `{"access_token", "token_type": "Bearer", "expires_in"}`, valid 15 minutes |
| `POST /api/orders` | customer | `201` reserved · `200` idempotent replay · `409` not enough stock · `422` unknown SKU or key reused with a different body · `400` invalid request |
| `GET /api/orders/{id}` | customer (own), staff | order; someone else's order is `404` |
| `POST /api/orders/{id}/pay` | payments | `200`, or `409` if the transition is not allowed |
| `POST /api/orders/{id}/ship` | staff | same |
| `POST /api/orders/{id}/cancel` | customer (own), staff | same |
| `GET /api/inventory`, `GET /api/inventory/{sku}` | anyone signed in | stock levels |
| `GET /api/inventory/low-stock` | staff | products at or below their reorder point |
| `GET /api/inventory/{sku}/movements?after=&limit=` | staff | stock journal (paged): every receipt, reservation, release and shipment |
| `POST /api/inventory`, `POST /api/inventory/{sku}/restock` | staff | add product / add stock |
| `PUT /api/inventory/{sku}/reorder-point` | staff | change when a product counts as low stock |
| `GET /api/analytics/daily-sales?sku=&from=&to=` | manager | units ordered, rejected, cancelled and shipped per day (max 366 days) |
| `POST /api/ai/questions` | manager | a question in plain language (EN/PL/RU) → the SQL that was run, the rows and a short answer · `422` not answerable · `503` model unavailable |
| `GET /actuator/modulith`, `/actuator/metrics` | manager | module structure, metrics; `/actuator/health` is public |

`401` means no valid token, `403` a role that may not do this. Anything not listed is refused.

Reserved orders must be paid within 15 minutes (`stockflow.orders.payment-timeout`). A background
job cancels overdue orders and returns their stock.

### Ask the data

Needs [Ollama](https://ollama.com) with the model (about 5 GB): `ollama pull qwen2.5-coder:7b`.

```bash
curl -s localhost:8080/api/ai/questions -H "Authorization: Bearer $(token manager)" -H 'Content-Type: application/json' \
  -d '{"question":"Which 3 days in November had the most units ordered?"}'
```

The answer includes the SQL that produced it. Everything else works without Ollama.

The `demo` profile also gives every product a few months of sales history (for charts and
forecasts). It fills past days that have
no figures yet; days with real sales are left alone. Demo only: generated and real figures are not
told apart.

## Tests

```bash
./mvnw verify   # unit tests + module checks + integration tests (needs Docker)
```

Coverage report: `target/site/jacoco/index.html`. The build fails below 80% line coverage.

| Test | What it proves |
| --- | --- |
| `ConcurrentOrdersIT` | 50 parallel orders for 10 units → exactly 10 succeed, stock ends at 0 (repeated 3×) |
| `MultiLineOrdersIT`, `ReservationDeadlockIT` | multi-line orders are all or nothing under contention and never deadlock |
| `IdempotencyIT` | retries and 10 concurrent requests with one key create one order and reserve stock once |
| `OrderLifecycleIT` | reserve → pay → ship / cancel moves stock correctly, multi-line orders are all or nothing |
| `OutboxToKafkaIT` | every status change reaches Kafka keyed by order id, in order; delivered outbox entries are cleared |
| `AccessControlIT` | the audit's attacks over real HTTP: paying, shipping or cancelling as the wrong role, reading or cancelling another customer's order, forged and unsigned tokens, idempotency keys shared between customers |
| `ApiErrorsIT` | every client error is a `problem+json` response with the right status and no SQL in it |
| `ModularityTests` | no module touches another module's internals; writes C4/PlantUML diagrams to `target/spring-modulith-docs` |
| `PaymentTimeoutIT` | unpaid orders are cancelled after the deadline; a payment racing the job, or two job instances, never release stock twice; a full batch of orders that cannot be cancelled does not hide the ones behind it |
| `StockJournalIT` | every stock change is journaled with its order; a rejected order leaves no trace |
| `ReorderPointIT` | products show up as low stock exactly when they reach the reorder point |
| `SalesProjectionIT` | orders reach daily sales through Kafka; a redelivered event counts once; a malformed one, or one dated in the future or long ago, goes to the dead-letter topic without blocking the next; days follow the shop's time zone |
| `SalesHistoryGeneratorIT`, `DemandModelTest` | demo history is reproducible, realistic (weekly pattern, trend) and never overwrites real sales |
| `OrderEventContractTest` | analytics reads exactly the JSON the orders module publishes, and refuses huge quantities or odd SKUs |
| `SqlGuardTest` | 83 cases: valid report queries pass; writes, other tables, dangerous functions and the attacks from the security review are refused |
| `ReadOnlyQueryRunnerIT` | with the guard skipped on purpose, the database still refuses: other tables, writes, role reset, slow and huge queries |
| `DataQuestionsIT` | the whole question flow with a scripted model: answer, repair after a rejection or timeout, give up, model down, audit log |
| `TextToSqlEval` (manual, `-Peval`) | accuracy on 30 questions against the real model: see ADR 0006 |
| `OrderTest`, `OrderLineTest`, `OrderStatusTest` | the aggregate, its value objects, and all 36 state transitions against the spec |

## Roadmap

- [x] **Core:** modules, order state machine, idempotency, oversell protection, outbox → Kafka, CI
- [x] **Warehouse basics:** payment timeout, stock journal, reorder points, Swagger UI, coverage gate
- [x] **Analytics:** Kafka consumer → daily sales read model, idempotent, dead-letter topic, demo history
- [x] **Security:** JWT sign-in, four roles, order ownership, fail-closed rules (from a full security audit)
- [ ] **Observability:** Micrometer metrics, tracing, k6 load test with p95 numbers
- [x] **AI, part 1:** questions about the data in plain language, with SQL guardrails, an audit log
  and a measured accuracy. Spring AI, local and free via Ollama
- [ ] **AI, part 2:** reorder forecast (formulas in code, the model explains), PL/EN product descriptions
- [ ] **Admin:** React dashboard for orders, stock and AI answers
- [ ] **Cloud:** AWS on a free-tier budget, Terraform, deploy from GitHub Actions

Full product description (RU): [docs/PROJECT.md](docs/PROJECT.md)

## Architecture decisions

- [0001 Modular monolith](docs/adr/0001-modular-monolith.md)
- [0002 Transactional outbox](docs/adr/0002-transactional-outbox.md)
- [0003 Oversell protection](docs/adr/0003-oversell-protection.md)
- [0004 Locking order status changes](docs/adr/0004-locking-order-status-changes.md)
- [0005 Analytics read model fed from Kafka](docs/adr/0005-analytics-read-model-from-kafka.md)
- [0006 Guardrails for SQL written by a language model](docs/adr/0006-guardrails-for-generated-sql.md)
- [0007 Authentication and roles](docs/adr/0007-authentication-and-roles.md)

Code conventions: [docs/CONVENTIONS.md](docs/CONVENTIONS.md)
