---
status: accepted
date: 2026-12-10
---

# ADR-0006: A number gets only a few payment requests per payment window

## Context and Problem Statement

`POST /orders` needs no account, and it sends a mobile-money prompt to whatever number the request names.
Anyone could use it to flood a stranger's phone with payment prompts, and a prompt approved by mistake takes real money.
OWASP lists this as API6:2023, Unrestricted Access to Sensitive Business Flows. The GSMA mobile money API guidelines ask for rate limiting to prevent abuse.

## Considered Options

* Leave it until customers have accounts
* One waiting request per number
* A cap on the requests still waiting for a number
* A cap on the requests sent to a number in one payment window
* Rate limiting by IP address

## Decision Outcome

Chosen option: "A cap on the requests sent to a number in one payment window".
The server refuses a new order when `MAX_PROMPTS_PER_NUMBER` (3) orders for that number were placed within the payment window (5 minutes by default). It counts every such order, whatever happened to it since.
A retry with the same idempotency key is answered before the cap is checked, so it still returns its order.

Counting only the requests still waiting was the first design, and review rejected it. Whoever places an order holds its token, so they could place three, cancel three, and repeat without limit.
One request per number would be stricter, but it breaks the recovery in ADR-0001. When a reply is lost and the customer then changes the cart, the app starts a fresh checkout while the first request is still waiting.
Rate limiting by IP address was rejected as the only control because mobile carriers put many customers behind one address.

### Consequences

* Good, because this server sends a number at most three prompts per payment window, and cancelling or paying does not buy another.
* Good, because the lost-reply and changed-cart recovery still works.
* Bad, because a customer who places three orders within five minutes must wait before a fourth.
* Bad, because a stranger can use up a number's three requests and keep its owner from ordering with it for as long as they keep doing so. The owner sees a clear message, but only proof that the customer owns the number (a one-time code, or Play Integrity) removes this. That is on the roadmap as FOOD-36.

Without proof of ownership, any limit per number can be used to lock that number out, and no limit lets it be flooded. The lockout was accepted as the lesser harm. It costs the owner the use of one number on this service for a while. A flood can cost them money, because one prompt approved by mistake pays for a stranger's order.
A limit per IP address in front of the cap would not stop the lockout. The lockout takes only three requests in five minutes, and a limit low enough to stop that would also block ordinary customers who share a carrier address.

## Confirmation

`InMemoryFoodBackendTest.aNumberGetsOnlyAFewPaymentRequestsPerWindow` covers the refusal, another number being unaffected, an idempotent retry, cancelled and paid orders still counting, and the cap lifting in the next window.
A live run against the Netty server returned HTTP 422 for the fourth request on one number.
