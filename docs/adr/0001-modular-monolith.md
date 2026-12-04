# ADR 0001: Modular monolith with Spring Modulith

- Status: accepted
- Date: 2026-11-04

## Context

StockFlow has a handful of clear domains (orders, inventory, later analytics and AI). It is built and
run by one developer and deployed on a free-tier-sized budget. Microservices would add network
calls, distributed transactions and several deployments without solving a real problem at this
scale.

## Decision

One deployable Spring Boot application, split into modules by top-level package
(`dev.stockflow.orders`, `dev.stockflow.inventory`, ...). Each module exposes a small public API in
its base package and hides the rest in `internal`. Spring Modulith verifies these rules in
`ModularityTests`, so a forbidden dependency fails the build.

Modules talk to each other through public Java APIs (synchronous) or domain events (asynchronous).

## Consequences

- One database transaction can cover an order and its stock reservation, which keeps the
  oversell guarantee simple (ADR 0003).
- Module boundaries are enforced, so a module can be extracted into a service later if load or
  team size requires it. Events already go through Kafka (ADR 0002).
- Spring Modulith generates component diagrams from the code (`target/spring-modulith-docs`).
