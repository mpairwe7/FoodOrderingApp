---
status: accepted
date: 2026-12-10
---

# ADR-0005: Payment requests expire, enforced on read and by a sweeper

## Context and Problem Statement

An order waits in AWAITING_PAYMENT until the customer approves the MoMo prompt on their phone.
If they never answer, or the provider's callback is lost (MTN sends it once, with no retry), the order would wait forever and the customer would see "Approve the payment on your phone" indefinitely.

## Considered Options

* Rely on the provider callback
* A background job that expires old requests
* An expiry applied on every read, plus a background sweeper

## Decision Outcome

Chosen option: "An expiry applied on every read, plus a background sweeper".
An order still awaiting payment after the window (5 minutes by default, `PAYMENT_WINDOW_SECONDS`) becomes PAYMENT_EXPIRED the moment anything reads it.
A 30-second sweeper also expires overdue requests, so live trackers hear about it without polling.
PAYMENT_EXPIRED is final, so a payment that lands later is refused.

### Consequences

* Good, because correctness never depends on the sweeper running on time.
* Good, because the customer always reaches a clear end state. The order carries `payBy`, so the app says when the request expires, and afterwards tells the customer to decline a prompt that still appears.
* Bad, because a late payment that the provider did take needs a refund; that reconciliation path is on the roadmap (FOOD-11).

## Confirmation

`InMemoryFoodBackendTest` covers expiry on read at the window boundary, the sweeper expiring only overdue requests, and refusing a late payment.
