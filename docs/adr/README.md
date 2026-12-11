# Architecture decision records

Each record follows [MADR 4.0](https://adr.github.io/madr/).

| ADR | Title | Status |
|---|---|---|
| [ADR-0001](ADR-0001-idempotent-mobile-money-checkout.md) | Idempotent mobile-money checkout priced by the server | Accepted |
| [ADR-0002](ADR-0002-clean-architecture-with-use-cases.md) | Clean Architecture with use cases only where there is logic | Accepted |
| [ADR-0003](ADR-0003-order-tracking-over-websocket.md) | Order tracking over a per-order WebSocket that resends the current state | Accepted |
| [ADR-0004](ADR-0004-per-order-access-tokens.md) | Per-order access tokens for reading and tracking orders | Accepted |
| [ADR-0005](ADR-0005-payment-request-expiry.md) | Payment requests expire, enforced on read and by a sweeper | Accepted |
| [ADR-0006](ADR-0006-cap-payment-requests-per-number.md) | A number gets only a few payment requests per payment window | Accepted |
| [ADR-0007](ADR-0007-tracking-ends-on-refusal-and-detects-dead-connections.md) | Tracking ends when the server refuses the order, and notices dead connections | Accepted |
| [ADR-0008](ADR-0008-screen-tests-on-the-jvm.md) | Screen tests run on the JVM with Robolectric | Accepted |
| [ADR-0009](ADR-0009-refusal-codes-and-confirmed-totals.md) | Refusals carry a code, and the server refuses a total the customer didn't see | Accepted |
| [ADR-0010](ADR-0010-orders-stored-in-postgres.md) | Orders are kept in Postgres, such as Neon, and access tokens only as hashes | Accepted |
| [ADR-0011](ADR-0011-order-history-and-tested-migrations.md) | The phone keeps every order as a receipt, and each database migration has a test | Accepted |
