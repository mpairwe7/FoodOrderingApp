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

In front of the cap, the server limits `POST /orders` to 30 requests a minute per client address with Ktor's RateLimit plugin. Over the limit it answers 429 with `Retry-After`. Other routes are not limited. The app then asks the customer to wait a minute and keeps the checkout key, so paying again later can't place a second order.

The client address depends on how requests reach the server, so the operator states it in `TRUSTED_PROXY_HOPS`:

* When it is unset, the per-address limit is off, and the server says so in one line at startup. Most hosting platforms put a reverse proxy in front of the server, and then every request comes from the proxy's address. A limit on that address would let one client use up every customer's allowance. A wrong edge limit does more harm than none, because the cap on each number already stops a flood of prompts.
* With `0`, clients connect directly, and the key is the address of the connection.
* With `1` or more, the platform's proxies append that many entries to `X-Forwarded-For` on each request. The first of those entries is the client's address, and the server uses it. Entries before it were written by the client and can be forged, so they are never used. A request with fewer entries didn't come through the proxies, and the server uses the address of the connection. Some platforms append more than one entry per request. Google Cloud's external Application Load Balancer appends the client's address and its own, so it needs `2`.

The server reads every `X-Forwarded-For` line in order, because some proxies, such as HAProxy, add a line of their own after the client's instead of extending it. It reads the header itself and installs no forwarded-headers plugin. Ktor's `XForwardedHeaders` reads only the first line, so behind such a proxy the client chose its key. The plugin also trusted a client's `X-Forwarded-Host`, `X-Forwarded-Proto` and `X-Forwarded-Port`, and a request whose `X-Forwarded-Port` wasn't a number failed with 500 before routing.

A port after an address is dropped, because some platforms write `203.0.113.1:5678` or `[2001:db8::1]:443`, and every connection would otherwise get a limit of its own. An IPv6 address is keyed on its /64 prefix, because one device can use any address in its /64. An IPv4 address is kept whole.

On the first `POST /orders` after it starts, the server logs at INFO how many `X-Forwarded-For` entries arrived and which one the limit uses. It logs no address. The operator checks `TRUSTED_PROXY_HOPS` against that line by sending the first order request with no `X-Forwarded-For` header of their own.

Counting only the requests still waiting was the first design, and review rejected it. Whoever places an order holds its token, so they could place three, cancel three, and repeat without limit.
One request per number would be stricter, but it breaks the recovery in ADR-0001. When a reply is lost and the customer then changes the cart, the app starts a fresh checkout while the first request is still waiting.
Rate limiting by IP address was rejected as the only control because mobile carriers put many customers behind one address. It is kept in front of the cap with a high limit, so it stops only a flood.

### Consequences

* Good, because this server sends a number at most three prompts per payment window, and cancelling or paying does not buy another.
* Good, because the lost-reply and changed-cart recovery still works.
* Bad, because a customer who places three orders within five minutes must wait before a fourth.
* Bad, because a stranger can use up a number's three requests and keep its owner from ordering with it for as long as they keep doing so. The owner sees a clear message, but only proof that the customer owns the number (a one-time code, or Play Integrity) removes this. That is on the roadmap as FOOD-36.
* Good, because with `TRUSTED_PROXY_HOPS` set, one client can't flood `POST /orders`. Each address's counter is dropped a minute after its last request, so memory grows only with the addresses seen in the last minute.
* Bad, because customers who share a carrier address share its 30 requests a minute. When a busy address reaches the limit, those customers wait up to a minute.
* Bad, because a client that holds a larger IPv6 prefix, such as a /48, holds 65,536 /64s and so as many separate limits. The cap per number still limits the prompts any one number gets.
* Bad, because the edge limit is off until the operator sets `TRUSTED_PROXY_HOPS`, and a wrong value does harm. Too low, and every customer behind the same proxy shares one limit. Too high, and a client picks its own address by forging the header. A value that isn't a number stops the server at startup.

Without proof of ownership, any limit per number can be used to lock that number out, and no limit lets it be flooded. The lockout was accepted as the lesser harm. It costs the owner the use of one number on this service for a while. A flood can cost them money, because one prompt approved by mistake pays for a stranger's order.
A limit per IP address in front of the cap would not stop the lockout. The lockout takes only three requests in five minutes, and a limit low enough to stop that would also block ordinary customers who share a carrier address.

## Confirmation

`InMemoryFoodBackendTest.aNumberGetsOnlyAFewPaymentRequestsPerWindow` covers the refusal, another number being unaffected, an idempotent retry, cancelled and paid orders still counting, and the cap lifting in the next window.
A live run against the Netty server returned HTTP 422 for the fourth request on one number.

`ServerTest` covers the edge limit. A direct client gets 429 with `Retry-After`, and the app's client sees HTTP 429. Behind one proxy, two client addresses get separate limits, and a forged first `X-Forwarded-For` entry doesn't give a client a fresh limit. On a real Netty server, a forged first `X-Forwarded-For` line before the proxy's own line doesn't either. Behind proxies that append two entries, the first of them is the client. A request with fewer entries than the hops is keyed on the connection. A port after an IPv4 address or a bracketed IPv6 address is not part of the key. Two addresses in one IPv6 /64 share a limit. With the hops unset, no request is limited. `/menu` is never limited, and a client's `X-Forwarded-Port: x` doesn't break it. The first `POST /orders` logs how many entries arrived and which one is used, and no address.
A mutation run confirmed that the forged-entry and IPv6 tests fail when the server trusts the first entry or keys IPv6 on the whole address.
Against the code that used `XForwardedHeaders`, the Netty two-line test, the fewer-entries test, both port tests, the log test and the `X-Forwarded-Port` test failed.
A live run on Netty with `TRUSTED_PROXY_HOPS=1` sent 31 order requests, each with a different forged first `X-Forwarded-For` line and the same second line. The 31st got 429. The same address with a port also got 429, and a bracketed IPv6 address with a port did not. `/menu` with `X-Forwarded-Port: x` answered 200. The server logged once that the first request had 2 entries and that the limit used entry 2.
An earlier live run on Netty found that with the hops unset no request got 429 and the startup line appeared, and that `TRUSTED_PROXY_HOPS=one` stopped the server at startup. That code has not changed since.
`PlaceOrderUseCaseTest` checks that the app answers a 429 at once, without retrying, and keeps the key, so a later tap returns the order an earlier attempt placed.
