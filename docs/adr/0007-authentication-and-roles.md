# 0007. Authentication and roles

Date: 2026-12-07

## Status

Accepted

## Context

A security audit of the whole application (after week 3) found that no endpoint checked who was
calling. Order ids are not secret: the stock journal lists them and the data questions can return
them. So anyone could:

- mark any order paid without paying, then have it shipped;
- cancel other customers' orders, including paid ones;
- reserve all stock with fresh idempotency keys, again every 15 minutes;
- invent stock, or plant text in product names that the language model later reads;
- read sales figures and ask questions about all of the shop's data.

Idempotency keys were also global: another client sending a known key got someone else's order.

## Decision

**Stateless bearer tokens.** `POST /api/auth/token` takes a username and password (HTTP Basic)
and returns a signed JWT (HS256, 15 minutes, claims `sub` and `roles`), in the shape of an OAuth 2.0
token response. Every other call sends `Authorization: Bearer`. Spring Security's resource server
checks the signature, issuer and expiry.

- No session and no cookie, so a browser never attaches credentials on its own: no CSRF, and CSRF
  protection is off.
- Moving to a real authorization server (Keycloak, Cognito) later replaces the token endpoint and
  the decoder's key; the rules and the controllers stay as they are.
- The signing key comes from `TOKEN_SECRET`. Without it each start makes a random key: safe for one
  instance, and nobody ships a well-known default key by accident.

**Four roles, one place for the rules.** `SecurityConfiguration` lists every endpoint with the roles
that may call it and refuses everything else (`denyAll`), so a new controller is closed until
someone decides who may use it.

| Role | May |
| --- | --- |
| CUSTOMER | browse stock, place orders, see and cancel own orders |
| STAFF | stock changes and journal, low stock, ship, see and cancel any order |
| MANAGER | sales analytics, questions about the data, actuator (except health) |
| PAYMENTS | mark orders paid: stands in for the payment provider's signed callback |

**Ownership in the orders module.** An order stores the customer who placed it (V11). A customer
asking for, or cancelling, someone else's order gets `404`, the same answer as for an id that does
not exist, so ids reveal nothing. Idempotency keys are unique per customer.

**Users from configuration.** Sign-ins are defined per environment (`stockflow.security.users`,
passwords bcrypt-encoded). None by default; the `demo` profile and the tests define their own.

## Consequences

- Every API call needs a token; Swagger UI has an Authorize button for it.
- The stock journal no longer shows order ids to customers (staff only).
- Not covered yet, and planned with the cloud deployment: users in a database or an identity
  provider, per-client rate limits (sign-in attempts and data questions), and a real payment
  callback with a signature instead of a PAYMENTS sign-in.
- Fixed together with this, from the same audit: a stock limit per product (V12) so releasing a
  reservation cannot overflow; the payment timeout job walks overdue orders by position, so orders
  it cannot cancel no longer block the rest; order events from Kafka are checked for plausible
  quantities, SKUs and times; SKUs are limited to letters, digits, `.`, `-` and `_` (which also makes
  the request fingerprint unambiguous); CI runs with a read-only token and actions pinned by commit.
- Still open from the audit: Kafka without authentication (the broker is reachable from this
  machine only; SASL/ACLs come with the cloud setup), default passwords in `application.yml`,
  request body size limits, paging for the product list, and checking the numbers in AI summaries
  against the result (planned with the forecast).
