# ADR 0002: Transactional outbox via the Spring Modulith event registry

- Status: accepted
- Date: 2026-11-04

## Context

Other systems (analytics, notifications, the AI forecaster) need to know when an order changes
status. Writing to the database and then sending to Kafka is a dual write: if the app crashes
between the two, the event is lost, or it is sent for an order that was rolled back.

## Decision

Use the Spring Modulith event publication registry as a transactional outbox:

1. `Orders` publishes `OrderStatusChanged` as a Spring application event inside the order's
   transaction.
2. The registry stores it in the `event_publication` table in the same transaction.
3. After commit, the event is externalized to the Kafka topic `stockflow.orders`
   (`@Externalized`, keyed by order id so one order's events stay in order). The row is then marked
   completed.
4. Undelivered rows are re-sent on restart
   (`spring.modulith.events.republish-outstanding-events-on-restart=true`).
5. Delivered rows are deleted (`spring.modulith.events.completion-mode=delete`), so the table only
   holds what is still in flight.

The registry is the JPA one (`spring-modulith-starter-jpa`). The `event_publication` table is
created by Flyway (V2) with the columns of the official PostgreSQL schema of Spring Modulith 2.1.

## Consequences

- No event is lost and no event is sent for a rolled-back order.
- Delivery is at-least-once: consumers must be idempotent (dedupe by order id + status).
- `OutboxToKafkaIT` checks the full path: HTTP request → outbox row → Kafka message.
- Alternatives considered: Debezium CDC (more infrastructure), a hand-written outbox poller (more
  code to own).
