# StockFlow

Order and inventory system for an online shop, with AI analytics on top.

**The core guarantee:** StockFlow never sells more than is in the warehouse, even when 50 customers
press "buy" on the last 10 units at the same moment. This is proven by an integration test against
real PostgreSQL and Kafka on every build.

![CI](https://github.com/danik3422/stockflow/actions/workflows/ci.yml/badge.svg)

## Tech stack

Java 21 · Spring Boot 4.1 · Spring Modulith 2.1 · PostgreSQL 18 · Kafka 4.4 · Flyway ·
Testcontainers · GitHub Actions. Planned: Spring AI + Ollama, React admin, AWS + Terraform.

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
    end
    orders -->|same transaction| db[(PostgreSQL<br/>orders, stock_item,<br/>event_publication = outbox)]
    inventory --> db
    db -.->|after commit| kafka[[Kafka<br/>stockflow.orders]]
    kafka -.-> consumers[analytics, AI forecast, ...]
```

### Key design decisions

| Problem | Solution | Where |
| --- | --- | --- |
| Overselling under concurrency | One `UPDATE ... WHERE available >= :q` per line + `CHECK (available >= 0)` | [ADR 0003](docs/adr/0003-oversell-protection.md), [StockRepository](src/main/java/dev/stockflow/inventory/internal/StockRepository.java) |
| Lost or phantom events (dual write) | Transactional outbox via Spring Modulith event registry → Kafka | [ADR 0002](docs/adr/0002-transactional-outbox.md), [OrderStatusChanged](src/main/java/dev/stockflow/orders/OrderStatusChanged.java) |
| Client retries create duplicate orders | `Idempotency-Key` header, unique index, request hash check | [OrderService](src/main/java/dev/stockflow/orders/internal/OrderService.java) |
| Invalid status changes | Explicit state machine, illegal transitions → `409` | [OrderStatus](src/main/java/dev/stockflow/orders/OrderStatus.java) |
| Payment and timeout job racing on one order | Order row locked before stock is touched | [ADR 0004](docs/adr/0004-locking-order-status-changes.md) |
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
./mvnw spring-boot:run
```

Or start the app with throwaway containers and no compose file:

```bash
./mvnw spring-boot:test-run   # runs TestStockflowApplication with Testcontainers
```

### Try it

Open http://localhost:8080: it redirects to Swagger UI, where every endpoint can be called from the
browser. Or use curl:

```bash
# add a product with 10 units
curl -s localhost:8080/api/inventory -H 'Content-Type: application/json' \
  -d '{"sku":"PALLET-EU","name":"Euro pallet","quantity":10}'

# place an order (repeat the same command: you get the same order back, stock is reserved once)
curl -si localhost:8080/api/orders -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 7f9c1a2e-demo' \
  -d '{"lines":[{"sku":"PALLET-EU","quantity":3}]}'

# move it through the lifecycle
curl -s -X POST localhost:8080/api/orders/{id}/pay
curl -s -X POST localhost:8080/api/orders/{id}/ship
```

| Endpoint | Result |
| --- | --- |
| `POST /api/orders` | `201` reserved · `200` idempotent replay · `409` not enough stock · `422` unknown SKU or key reused with a different body · `400` invalid request |
| `GET /api/orders/{id}` | order |
| `POST /api/orders/{id}/pay`, `/ship`, `/cancel` | `200`, or `409` if the transition is not allowed |
| `GET /api/inventory`, `GET /api/inventory/{sku}` | stock levels |
| `GET /api/inventory/low-stock` | products at or below their reorder point |
| `GET /api/inventory/{sku}/movements?after=&limit=` | stock journal (paged): every receipt, reservation, release and shipment |
| `POST /api/inventory`, `POST /api/inventory/{sku}/restock` | add product / add stock |
| `PUT /api/inventory/{sku}/reorder-point` | change when a product counts as low stock |

Reserved orders must be paid within 15 minutes (`stockflow.orders.payment-timeout`). A background
job cancels overdue orders and returns their stock.
| `GET /actuator/modulith` | module structure at runtime |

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
| `ApiErrorsIT` | every client error is a `problem+json` response with the right status and no SQL in it |
| `ModularityTests` | no module touches another module's internals; writes C4/PlantUML diagrams to `target/spring-modulith-docs` |
| `PaymentTimeoutIT` | unpaid orders are cancelled after the deadline; a payment racing the job, or two job instances, never release stock twice |
| `StockJournalIT` | every stock change is journaled with its order; a rejected order leaves no trace |
| `ReorderPointIT` | products show up as low stock exactly when they reach the reorder point |
| `OrderTest`, `OrderLineTest`, `OrderStatusTest` | the aggregate, its value objects, and all 36 state transitions against the spec |

## Roadmap

- [x] **Core:** modules, order state machine, idempotency, oversell protection, outbox → Kafka, CI
- [x] **Warehouse basics:** payment timeout, stock journal, reorder points, Swagger UI, coverage gate
- [ ] **Observability:** Micrometer metrics, tracing, k6 load test with p95 numbers
- [ ] **AI:** natural-language questions about the data (read-only SQL with guardrails), reorder
  forecast, PL/EN product descriptions. Spring AI, local and free via Ollama
- [ ] **Admin:** React dashboard for orders, stock and AI answers
- [ ] **Cloud:** AWS on a free-tier budget, Terraform, deploy from GitHub Actions

Full product description (RU): [docs/PROJECT.md](docs/PROJECT.md)

## Architecture decisions

- [0001 Modular monolith](docs/adr/0001-modular-monolith.md)
- [0002 Transactional outbox](docs/adr/0002-transactional-outbox.md)
- [0003 Oversell protection](docs/adr/0003-oversell-protection.md)
- [0004 Locking order status changes](docs/adr/0004-locking-order-status-changes.md)

Code conventions: [docs/CONVENTIONS.md](docs/CONVENTIONS.md)
