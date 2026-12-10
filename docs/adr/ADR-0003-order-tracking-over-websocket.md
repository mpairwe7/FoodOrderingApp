---
status: accepted
date: 2026-12-10
---

# ADR-0003: Order tracking over a per-order WebSocket that resends the current state

## Context and Problem Statement

After paying, customers watch the order move from the kitchen to their door.
The connection may drop at any point, and an update sent during the drop must not be lost.

## Considered Options

* Poll `GET /orders/{id}` every few seconds
* One WebSocket per app for all events, with sequence numbers to detect gaps
* One WebSocket per order that sends the current state on connect, then every change

## Decision Outcome

Chosen option: "One WebSocket per order that sends the current state on connect, then every change".
The server subscribes to updates first and then sends the current order, so nothing can slip in between.
`OrderTracker` reconnects with backoff (1 s to 30 s, with jitter) and completes when the order reaches a final status.
The ViewModel shares the stream with `WhileSubscribed(5_000)`.

### Consequences

* Good, because a reconnect always shows the latest status without any gap detection.
* Good, because the socket closes once the order is finished or the screen is gone, which saves battery and data.
* Bad, because changes aren't delivered while the app is closed. Push notifications (FCM) would cover that.

[ADR-0007](ADR-0007-tracking-ends-on-refusal-and-detects-dead-connections.md) adds the cases this record left open: a refused socket, a dead connection, and the menu's banner.

## Confirmation

`ServerTest` checks that a client sees every status from awaiting payment to delivered over the WebSocket.
