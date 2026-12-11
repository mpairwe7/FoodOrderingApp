---
status: accepted
date: 2026-12-10
---

# ADR-0007: Tracking ends when the server refuses the order, and notices dead connections

## Context and Problem Statement

ADR-0003 reconnects the tracking socket with backoff whenever it ends without a final status. Three cases fell outside that rule.

1. The server no longer knows the order or the token. It closes the socket with code 1003, and the app reconnected forever. The order saved on the phone never finished, so the menu offered to reopen it forever.
2. A phone that loses its network sends no close frame. Neither side sent pings, so the app kept showing "Live updates" on a dead socket and the server kept the socket open.
3. Statuses were saved only while the order screen was open. Back on the menu, the "Your order" banner kept the last saved status, and could still say "Approve the payment on your phone" after the food was delivered.

## Considered Options

* Poll `GET /orders/{id}` from the menu
* Treat a refusal as final, send pings from both ends, and track the order from the menu as well

## Decision Outcome

Chosen option: "Treat a refusal as final, send pings from both ends, and track the order from the menu as well".

* `OrderTracker` reads the close reason. Code 1003 becomes `ConnectionState.Refused` and the flow ends. `RemoteOrderRepository` stops offering that order for reopening, and the order screen says the order can't be found and shows its reference.
* The saved copy stays on the phone. The order may have been paid for, and its id is all the customer has to quote. An earlier version of this change deleted the copy, and review rejected that.
* The server pings every 15 seconds and drops a socket that doesn't answer within 30 seconds.
* The app's OkHttp engine pings every 15 seconds. Ktor's own `pingInterval` setting does not apply to the OkHttp engine, so the interval is set on the OkHttp client. A ping that is still unanswered when the next one is due ends the socket, and the tracker shows "Offline" and reconnects.
* `MenuViewModel` collects `OrderRepository.track` for the active order while the menu is on screen. Every update is saved, and the banner shows the saved copy.

### Consequences

* Good, because an order the server lost shows a clear end state and stops using the battery.
* Good, because "Live updates" stops being shown 15 to 30 seconds after the network drops, instead of never.
* Good, because the banner and the order screen share one code path.
* Bad, because the menu holds a socket open while an order is in progress and the menu is on screen. It closes 5 seconds after the menu goes away.
* Bad, because the refusal was at first remembered only while the app ran. After a restart the banner showed that order again until the server refused it once more. Since [ADR-0011](ADR-0011-order-history-and-tested-migrations.md) the phone saves the refusal with the order, and keeps it in memory only when that write fails.
* Bad, because a refusal that arrives while the customer is on the menu removes the banner without a message. Since [ADR-0011](ADR-0011-order-history-and-tested-migrations.md) the order history lists that order and says the restaurant can't find it.

## Confirmation

* `ServerTest` checks that tracking with a wrong token or an unknown order ends with `Refused`.
* `SilentConnectionTest` runs `foodHttpEngine`, the engine the app is built with, against a server that accepts a WebSocket and then says nothing. With pings off the tracker stays "Live". With pings on it reports "Offline". The test uses a 300 ms interval. The app's 15 seconds is the function's default.
* `MenuViewModelTest` checks that the banner follows the order and disappears after a refusal. `RemoteOrderRepositoryTest` checks that the saved copy stays.
* A live run against the Netty server saw a ping after 15 seconds and close code 1003 for a wrong token. No automated test covers the server's ping settings.
