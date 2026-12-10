# FoodOrderingApp

A food ordering app for Android with mobile-money checkout and live order tracking.
Browse the menu, even offline. Fill a cart that survives app restarts. Pay with MTN MoMo or Airtel Money, then follow the order from the kitchen to your door.

| Module | What it is |
|---|---|
| `shared` | Kotlin Multiplatform core (JVM and iOS): money, cart and pricing rules, phone-number parsing, the order state machine, the API and WebSocket clients, and the restaurant backend logic |
| `app` | Android app: Jetpack Compose, type-safe Navigation, MVVM with Clean Architecture use cases, Room |
| `server` | Ktor server: menu and order REST endpoints, a WebSocket per order, and a simulated payment and kitchen |

## How it works

```mermaid
flowchart LR
    subgraph app [Android app]
        UI[Compose screens] --> VM[ViewModels]
        VM --> UC[PlaceOrderUseCase]
        VM --> Repo[Repositories]
        UC --> Repo
        Repo --> Room[(Room: menu, cart, checkout key)]
    end
    Repo -->|GET /menu, POST /orders| Server[Ktor server]
    Server -->|/orders/id/events WebSocket| Repo
```

**Paying can't charge twice.** Each checkout has an idempotency key saved in Room. Every attempt for that checkout sends the same key: automatic retries, and a second tap after the app was killed. If the first request reached the server but the reply was lost, the server recognises the key and returns the order it already made.
If the cart changed since that attempt, the server refuses the old key (`409`). The app then starts a fresh checkout once, by itself.

**The server sets the price.** The app sends item ids and quantities only. The server prices the order from its own menu and checks stock, quantity limits and the phone number, so a modified client can't change what it pays.

**Only the customer can read their order.** Placing an order returns a random access token to that client only. Reading the order or tracking it needs `Authorization: Bearer <token>`, and a wrong token looks exactly like an unknown order. An order id that leaks through a URL or a log reveals nothing.

**The order status is a state machine.** `OrderFlow` lists which status may follow which (awaiting payment, paid, preparing, out for delivery, delivered, or payment failed or cancelled). Illegal jumps, such as delivered before paid, are refused on the server.

**Tracking is live and misses nothing.** The order screen opens a WebSocket for that one order. The server sends the current status on every connect, then each newer one, so a reconnect after a network drop catches up without polling. The server keeps only each order's latest state, so a slow connection skips straight to the newest status instead of falling behind, and a burst of changes to other orders can't push this one's final status out. Each order carries a version that only goes up. The screen and the copy saved on the phone accept only a newer version, so a late reply can't take an order back from delivered to paid. The socket closes when the order is finished, and 5 seconds after the screen goes away.

**The menu works offline.** The saved menu shows at once, a download replaces it in a single transaction, and the top bar says when the saved copy is from.

## Where each concept lives

| Concept | Where |
|---|---|
| Jetpack Compose, Material 3, accessibility | `app/.../ui/menu`, `ui/cart`, `ui/order` (content descriptions on steppers, live region on the order status) |
| Type-safe Navigation Compose | `app/.../ui/FoodNavHost.kt`, with the order id as a typed route argument |
| MVVM | `MenuViewModel`, `CartViewModel`, `OrderViewModel`, each exposing one `StateFlow` |
| Clean Architecture | `app/.../domain` (interfaces and `PlaceOrderUseCase`), `app/.../data` (Room and network implementations) |
| Offline-first cache | `CachedMenuRepository`, `RoomCartRepository` |
| Retries and idempotency | `PlaceOrderUseCase`, `InMemoryFoodBackend.place` |
| Access control | Per-order bearer tokens in `InMemoryFoodBackend.order` and the server routes |
| REST and WebSockets | `shared/.../FoodApi.kt`, `shared/.../OrderTracker.kt`, `server/.../Application.kt` |
| Mobile money | `MobileMoneyNumber` (MTN and Airtel Uganda prefixes), payment prompt flow, failure path |
| Kotlin Multiplatform | `shared` builds for the JVM and iOS; CI runs its tests on both |
| Unit tests | `shared/src/commonTest`, `app/src/test`, `server/src/test` |

## Run it

You need JDK 17 and the Android SDK (API 35).

```bash
./gradlew :server:run
```

```bash
./gradlew :app:installDebug
```

The emulator reaches your computer at `10.0.2.2`, the default. For a phone on the same network, pass `-PfoodApiUrl=http://<your-computer>:8080` and add that address to `network_security_config.xml`.

The demo server confirms payments after a few seconds. A number ending in `000` (for example `0772 123 000`) declines, and one ending in `999` never answers, so the request expires after `PAYMENT_WINDOW_SECONDS` (300 by default). That way you can see both failure paths.
It keeps everything in memory, so restarting it clears orders.

## Test it

```bash
./gradlew :shared:jvmTest :server:test :app:testDebugUnitTest
```

On macOS, `./gradlew :shared:iosSimulatorArm64Test` runs the shared tests on the iOS simulator.

`PlaceOrderUseCaseTest` runs checkout against the real backend logic with a network that can fail before sending or lose the reply. It checks that a lost reply charges once, that an unreachable server keeps the cart and key, and that a changed cart starts a fresh checkout.

## Quality audit

The December 2026 audit of user flows, UX and robustness is in [docs/quality/ux-audit-2026-12.md](docs/quality/ux-audit-2026-12.md), and the reusable prompt behind it is [docs/quality/audit-prompt.md](docs/quality/audit-prompt.md). It added payment-request expiry, a required delivery address, cancelling a pending payment, reopening an order in progress, remembered checkout details, and Android 16 targeting.

## Decisions

See [docs/adr](docs/adr/README.md).

## License

[MIT](LICENSE)
