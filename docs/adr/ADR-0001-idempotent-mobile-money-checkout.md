---
status: accepted
date: 2026-12-10
---

# ADR-0001: Idempotent mobile-money checkout priced by the server

## Context and Problem Statement

Customers pay with MTN MoMo or Airtel Money on networks that drop requests.
If the order request reaches the server but the reply is lost, the app can't tell whether an order exists.
Retrying blindly can charge twice; not retrying can leave a paid order the customer never sees.
A modified client could also try to send its own prices.

## Considered Options

* Retry with a new request each time, and ask support to refund duplicates
* Never retry automatically, and ask the customer to check their SMS before paying again
* Send an idempotency key per checkout, retry with the same key, and let the server price the order

## Decision Outcome

Chosen option: "Send an idempotency key per checkout, retry with the same key, and let the server price the order".

* The key is created when a checkout starts and saved in Room, so it survives the app being killed.
* `PlaceOrderUseCase` retries network failures up to three times with backoff, using the same key. A 429 from the server's rate limit is not retried, and the key is kept, so a later tap still returns an order an earlier attempt placed ([ADR-0006](ADR-0006-cap-payment-requests-per-number.md)).
* The server stores a SHA-256 hash of the key with a fingerprint of the request (items, quantities, payer, address). With `DATABASE_URL` set, keys and orders survive a restart ([ADR-0010](ADR-0010-orders-stored-in-postgres.md)). The same key and fingerprint return the existing order with HTTP 200 and a new access token ([ADR-0004](ADR-0004-per-order-access-tokens.md)); a new key creates one with 201.
* The same key with a different fingerprint is refused with 409. The app starts one fresh checkout by itself.
* After an order is placed, the phone empties the cart and replaces the key in one database transaction (`FoodDao.finishCheckout`). If that fails, the cart keeps its items and its key, so paying again returns the same order.
* The request carries item ids, quantities and the total the customer saw. The server prices it from its menu and refuses sold-out items, bad quantities, invalid phone numbers and a total that differs from its own with 422 ([ADR-0009](ADR-0009-refusal-codes-and-confirmed-totals.md)). The total is not part of the fingerprint, so a retry of a placed order still returns it.

### Consequences

* Good, because a lost reply can never produce a second charge, and the customer always ends up seeing their order.
* Good, because prices and stock are decided in one place that the client can't tamper with.
* Bad, because the server must keep keys. A real backend would expire them after a day or so.
* Neutral, because the demo server simulates the payment callback. A real integration would wait for the MTN or Airtel callback before marking an order paid.

## Confirmation

`InMemoryFoodBackendTest` covers same-key retries, key reuse and server-side validation.
`PlaceOrderUseCaseTest` covers lost replies, an unreachable server, a changed cart and a cart that can't be emptied after the order, against the real backend logic. No test runs `finishCheckout` against a real database, so its both-or-neither behaviour rests on Room's `@Transaction`.
