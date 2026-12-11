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
`POST /orders` returns `PlacedOrder(order, accessToken)`. The token is a random UUID. The server keeps only its SHA-256 hash, in memory and in the database, so reading the data doesn't let anyone act as the customer ([ADR-0010](ADR-0010-orders-stored-in-postgres.md)).
A retry with the same idempotency key can't get the first token back from a hash, so it gets a new one. Every token issued for the order keeps working.
The server keeps the idempotency key only as a SHA-256 hash too. The database holds the items, payer and address a retry must repeat, so a stored key would let anyone with a copy replay the checkout and get a token.
`GET /orders/{id}` and `/orders/{id}/events` require `Authorization: Bearer <token>`.
A missing or wrong token gets the same answer as an unknown order (`404`, or the socket is refused), so the server doesn't confirm that an id exists.
The app passes the token to the order screen as a navigation argument, and keeps it nowhere else.

### Consequences

* Good, because an order id alone reveals nothing, without adding accounts to a guest checkout.
* Good, because idempotent retries still work. The retry gets a token that works, even when the first reply was lost.
* Neutral, because an order can have several valid tokens, one for each retry of its checkout. Getting another needs the checkout's random key and the same items, payer and address. A copy of the database holds only the key's hash, so it isn't enough.
* Bad, because a customer who reinstalls the app can't reopen an old order. Accounts would solve that if order history were needed.

## Confirmation

`InMemoryFoodBackendTest.ordersAreOnlyReadableWithTheirToken` and `ServerTest` (an order can only be read with its access token) cover the rule. `ServerTest` also tracks an order over the WebSocket with its token.
`InMemoryFoodBackendTest.retryWithTheSameKeyReturnsTheFirstOrder` and `ServerTest` check that a retry's token and the first token both work. `PostgresOrderStoreTest` checks that the stored rows hold each token's and checkout key's hash and no token or key, that a checkout replayed from a row's values gets no token for that order, and that tokens issued before a restart work after it.
