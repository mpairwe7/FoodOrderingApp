---
status: accepted
date: 2026-12-10
---

# ADR-0004: Per-order access tokens for reading and tracking orders

## Context and Problem Statement

`GET /orders/{id}` and the tracking WebSocket returned an order to anyone who knew its id, including what was ordered and the payer's phone number.
Order ids are random UUIDs, but ids end up in URLs, logs and screenshots, so knowing one must not be enough to read the order.

## Considered Options

* Rely on unguessable order ids
* Leave the payer out of read responses
* User accounts with sign-in
* A random access token per order, returned only to the client that placed it

## Decision Outcome

Chosen option: "A random access token per order, returned only to the client that placed it".
`POST /orders` returns `PlacedOrder(order, accessToken)`. A retry with the same idempotency key returns the same token.
`GET /orders/{id}` and `/orders/{id}/events` require `Authorization: Bearer <token>`.
A missing or wrong token gets the same answer as an unknown order (`404`, or the socket is refused), so the server doesn't confirm that an id exists.
The app passes the token to the order screen as a navigation argument, and keeps it nowhere else.

### Consequences

* Good, because an order id alone reveals nothing, without adding accounts to a guest checkout.
* Good, because idempotent retries still work: the retry gets the token back.
* Bad, because a customer who reinstalls the app can't reopen an old order. Accounts would solve that if order history were needed.

## Confirmation

`InMemoryFoodBackendTest.ordersAreOnlyReadableWithTheirToken` and `ServerTest` (an order can only be read with its access token) cover the rule. `ServerTest` also tracks an order over the WebSocket with its token.
