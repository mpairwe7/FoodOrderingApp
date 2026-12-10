# Architecture decision records

Each record follows [MADR 4.0](https://adr.github.io/madr/).

| ADR | Title | Status |
|---|---|---|
| [ADR-0001](ADR-0001-idempotent-mobile-money-checkout.md) | Idempotent mobile-money checkout priced by the server | Accepted |
| [ADR-0002](ADR-0002-clean-architecture-with-use-cases.md) | Clean Architecture with use cases only where there is logic | Accepted |
| [ADR-0003](ADR-0003-order-tracking-over-websocket.md) | Order tracking over a per-order WebSocket that resends the current state | Accepted |
| [ADR-0004](ADR-0004-per-order-access-tokens.md) | Per-order access tokens for reading and tracking orders | Accepted |
| [ADR-0005](ADR-0005-payment-request-expiry.md) | Payment requests expire, enforced on read and by a sweeper | Accepted |
