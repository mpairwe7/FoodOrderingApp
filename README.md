# FoodOrderingApp

A food ordering app for Android with mobile-money checkout and live order tracking.
Browse the menu, even offline. Fill a cart that survives app restarts. Pay with MTN MoMo or Airtel Money, then follow the order from the kitchen to your door.

| Module | What it is |
|---|---|
| `shared` | Kotlin Multiplatform core (JVM and iOS): money, cart and pricing rules, phone-number parsing, the order state machine, the API and WebSocket clients, and the restaurant backend logic |
| `app` | Android app: Jetpack Compose, type-safe Navigation, MVVM with Clean Architecture use cases, Room |
| `server` | Ktor server: menu and order REST endpoints, a WebSocket per order, a simulated payment and kitchen, and orders kept in Postgres when one is configured |

## How it works

```mermaid
flowchart LR
    subgraph app [Android app]
        UI[Compose screens] --> VM[ViewModels]
        VM --> UC[PlaceOrderUseCase]
        VM --> Repo[Repositories]
        UC --> Repo
        Repo --> Room[(Room: menu, cart, checkout key, orders)]
    end
    Repo -->|GET /menu, POST /orders| Server[Ktor server]
    Server -->|/orders/id/events WebSocket| Repo
    Server --> Postgres[("Postgres such as Neon: orders, checkout key and token hashes")]
```

**Paying can't charge twice.** Each checkout has an idempotency key saved in Room. Every attempt for that checkout sends the same key: automatic retries, and a second tap after the app was killed. If the first request reached the server but the reply was lost, the server recognises the key and returns the order it already made.
If the cart changed since that attempt, the server refuses the old key (`409`). The app then starts a fresh checkout once, by itself.

**The server sets the price, and the customer sees it before paying.** The app sends item ids, quantities and the total it showed. The server prices the order from its own menu and checks stock, quantity limits and the phone number, so a modified client can't change what it pays.
If a price changed since the menu was saved, or the server's delivery fee differs from the app's, the server refuses the order before any payment request and sends its prices and its total. The cart takes them, the screen names the new total, and the customer taps Pay again to send a request for it. The amount in the prompt is always the one on the Pay button.

**Refusals are in the app's words.** Each refusal carries a code, such as a sold-out dish or too many requests to one number, and the app shows its own text for it, with the dish's name where there is one. A problem with the number or the address appears under that field. A code the app doesn't know yet shows the server's message.

**Checkout says what the details are for.** A note under Pay says the number is used only for the payment request and the address only for delivery, that the restaurant keeps both with the order, and that the phone remembers them for next time.

**Only the customer can read their order.** Placing an order returns a random access token to that client only. Reading the order or tracking it needs `Authorization: Bearer <token>`, and a wrong token looks exactly like an unknown order. An order id that leaks through a URL or a log reveals nothing.
The server keeps only a hash of each token and of each checkout key. A copy of its database can't be used to track or cancel an order, or replayed to get a token for one. A retry of the same checkout gets a new token, and every token issued for the order works.

**Orders survive a restart.** With `DATABASE_URL` set, the server writes each order, status change, checkout key and token hash to Postgres before anyone sees the change, and loads them all when it starts. If the write fails, the request fails and nothing changes, so the app's retry with the same key is safe. If the write landed but its reply was lost, the next change to that order, or the next attempt of that checkout, reads the database and carries on from what it holds. Until then, reading or tracking the order shows it as the server last saw it. If the database can't say whether a checkout's order was saved, the server asks it again on the checkout's next attempt, before any check that could refuse the checkout.
Run one server instance only, because each one keeps the orders in memory and locks them in its own process. Deploy by stopping the old instance before starting the new one, such as with a `Recreate` strategy. A new instance loads the orders once, when it starts, so it wouldn't know an order the old one took after that.

**The order status is a state machine.** `OrderFlow` lists which status may follow which (awaiting payment, paid, preparing, out for delivery, delivered, or payment failed or cancelled). Illegal jumps, such as delivered before paid, are refused on the server.

**Tracking is live and misses nothing.** The order screen opens a WebSocket for that one order, and so does the menu while an order is in progress, so the "Your order" banner never shows an old status. The server sends the current status on every connect, then each newer one, so a reconnect after a network drop catches up without polling. The server keeps only each order's latest state, so a slow connection skips straight to the newest status instead of falling behind, and a burst of changes to other orders can't push this one's final status out. Each order carries a version that only goes up. The screen and the copy saved on the phone accept only a newer version, so a late reply can't take an order back from delivered to paid. The socket closes when the order is finished, and 5 seconds after the screen goes away.
Both ends send a ping every 15 seconds. A connection that died without a goodbye shows as offline within 30 seconds and reconnects, instead of claiming to be live.
If the server no longer knows the order, tracking stops, the screen says so and shows a reference to quote, and the phone stops offering to reopen it. The phone saves the refusal with the order, so the menu doesn't offer the order again after a restart.

**Every order is kept as a receipt.** "Your orders", in the menu's top bar, lists each order placed from this phone, newest first. A receipt shows the reference, when the order was placed, its status, each dish with its price, the delivery fee and the total. An order still in progress has a Track button. An order the server no longer knows asks the customer to quote its reference if money left their account. An order saved by an earlier version of the app shows only its total.
When the build sets a restaurant phone number, the order history and an order the server can't find offer "Call the restaurant on" that number. The button opens the phone's dialler with the number filled in, so the app needs no call permission. The repository sets no number, so the button stays hidden until you set `restaurantPhone`.

**A stranger's number gets a limited number of prompts.** The server sends a number at most three payment requests per payment window. Cancelling or paying one doesn't buy another.
Once you set `TRUSTED_PROXY_HOPS`, the server also accepts at most 30 order requests a minute from one client address and answers the rest with `429`. An IPv6 client counts as its whole /64, and a port after an address is ignored. The app then asks the customer to wait a minute and keeps the checkout key. Unset, this limit is off, because behind a proxy every customer would share the proxy's address.

**A failed payment isn't a dead end.** The order screen says when the payment request expires. If it is declined, expires or is cancelled, one tap puts the items back in the cart.

**It works with large text, a screen reader, and a wide window.** At 200% text on a small phone the cart button, Pay and Cancel stay on screen and readable. Progress steps and field errors carry a spoken state as well as a visual one. The menu shows two or three columns once the window is 640dp wide, as on a tablet, an unfolded foldable or a large phone held sideways, and forms stop at a readable width.

**The menu works offline.** The saved menu shows at once, a download replaces it in a single transaction, and the top bar says when the saved copy is from.

## Where each concept lives

| Concept | Where |
|---|---|
| Jetpack Compose, Material 3, accessibility | `app/.../ui/menu`, `ui/cart`, `ui/order`, `ui/history` (named controls, spoken step states, live regions for status and errors, autofill purposes on the checkout fields) |
| Adaptive layout and insets | `app/.../ui/Layout.kt` (system bars and camera cutout, reading width), the adaptive grid in `MenuScreen` |
| Type-safe Navigation Compose | `app/.../ui/FoodNavHost.kt`, with the order id as a typed route argument |
| MVVM | `MenuViewModel`, `CartViewModel`, `OrderViewModel`, `HistoryViewModel`, each exposing one `StateFlow` |
| Clean Architecture | `app/.../domain` (interfaces and `PlaceOrderUseCase`), `app/.../data` (Room and network implementations) |
| Offline-first cache | `CachedMenuRepository`, `RoomCartRepository` |
| Order history and receipts | `RemoteOrderRepository.history`, `app/.../ui/history`, and the call button in `app/.../ui/Components.kt` |
| Room migrations | `MIGRATION_1_2` and `MIGRATION_2_3` in `FoodDatabase.kt`, the exported schemas in `app/schemas`, `FoodDatabaseMigrationTest` |
| Retries and idempotency | `PlaceOrderUseCase`, `InMemoryFoodBackend.place` |
| Server storage | `OrderStore` (shared), `PostgresOrderStore` and `DatabaseSettings` (server) |
| Access control | Per-order bearer tokens in `InMemoryFoodBackend.order` and the server routes |
| REST and WebSockets | `shared/.../FoodApi.kt`, `shared/.../OrderTracker.kt`, `server/.../Application.kt` |
| Mobile money | `MobileMoneyNumber` (MTN and Airtel Uganda prefixes), payment prompt flow, failure path |
| Kotlin Multiplatform | `shared` builds for the JVM and iOS; CI runs its tests on both |
| Unit tests | `shared/src/commonTest`, `app/src/test`, `server/src/test` |
| Screen tests | `app/src/test/.../ui/ScreensTest.kt` renders the screens on the JVM at phone and tablet sizes and at 200% text |

## Run it

You need JDK 17 and the Android SDK (API 36).

```bash
./gradlew :server:run
```

```bash
./gradlew :app:installDebug
```

The emulator reaches your computer at `10.0.2.2`, the default. For a phone on the same network, pass `-PfoodApiUrl=http://<your-computer>:8080` and add that address to `network_security_config.xml`.
To show customers a number to call, pass `-PrestaurantPhone=<number>`, or set `restaurantPhone=<number>` in `~/.gradle/gradle.properties`. The number may hold digits, spaces, `+`, `-` and brackets, and the build stops on any other character. Quote it on the command line if it has spaces. Without it, the app shows no call button.

The demo server confirms payments after a few seconds. A number ending in `000` (for example `0772 123 000`) declines, and one ending in `999` never answers, so the request expires after `PAYMENT_WINDOW_SECONDS` (300 by default). That way you can see both failure paths.
Without `DATABASE_URL`, it keeps orders in memory and says so when it starts, so restarting it clears them. Set `DATABASE_URL` to a Postgres connection string to keep them, as in [Keep orders in Neon](#keep-orders-in-neon).
Set `TRUSTED_PROXY_HOPS` to the number of `X-Forwarded-For` entries your platform's proxies append to each request, or `0` when clients connect to the server directly. It counts entries, not proxies, and some platforms append more than one. Google Cloud's external Application Load Balancer appends the client's address and its own, so it needs `2`.
To check the number, send the server's first order request yourself, with no `X-Forwarded-For` header of your own. The server logs once, at INFO, how many entries that request carried, and which one the limit uses. It logs no address.

### Keep orders in Neon

1. Create a project at [console.neon.tech](https://console.neon.tech).
2. Click **Connect** in the Console. In the **Connect to your branch** dialog, turn off **Connection pooling** and copy the connection string. It looks like `postgresql://user:password@ep-example-123456.eu-central-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require`.
3. Set it in the environment of the server, and keep it out of the repository:

   ```bash
   export DATABASE_URL='postgresql://user:password@ep-example-123456.eu-central-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require'
   ```

4. Start the server with `./gradlew :server:run`. It creates the `orders` table if it is missing and logs how many orders it loaded.

Use the direct string, without `-pooler` in the host. This server is one long-running process with a pool of at most four connections, so Neon's pooler adds a hop and saves nothing. The pooler may also run a query on a connection that never received the server's `statement_timeout`. The pooled string still works. For another Postgres, `DATABASE_URL` can also be a `jdbc:postgresql://` URL.
Neon suspends a database after 5 idle minutes. The server closes idle connections after about a minute so that the database can sleep, and the first request after that waits a few hundred milliseconds while it wakes. See [ADR-0010](docs/adr/ADR-0010-orders-stored-in-postgres.md).
Postgres cancels a statement after 20 seconds, and a database call that gets no reply fails after 30 seconds.
`GET /health` answers at once. It answers 503 only when a database call has run for more than 45 seconds, longer than its timeouts allow. Only a stuck call runs that long, and a restart frees it. A slow or unreachable database doesn't fail the check. A restart wouldn't bring the database back, and the server can't start without it. Point the platform's health check at `GET /health` with a timeout of at least 2 seconds and a failure threshold of 3, for example.

## Test it

```bash
./gradlew :shared:jvmTest :server:test :app:testDebugUnitTest
```

On macOS, `./gradlew :shared:iosSimulatorArm64Test` runs the shared tests on the iOS simulator.

`PlaceOrderUseCaseTest` runs checkout against the real backend logic with a network that can fail before sending or lose the reply. It checks that a lost reply charges once, that an unreachable server keeps the cart and key, and that a changed cart starts a fresh checkout. It also checks that a changed price updates the cart and the next tap orders once, that a server with a different delivery fee is paid its own total on the next tap, and that a `429` stops at once and keeps the key.

`ScreensTest` renders the menu, cart, order and order history screens with Robolectric, with no emulator. It checks that controls stay on screen and readable at 200% text on a 320dp phone, that the layout uses a tablet's width, and that a screen reader gets names and states. The first run downloads an Android 15 image for Robolectric.

`FoodDatabaseMigrationTest` writes rows into a database from each earlier version of the app, migrates it, and reads the rows back. It checks every result against the schema Room exported to `app/schemas`, and opens old databases through the app's own builder. It runs with Robolectric too, so the debug build carries the schemas as assets.

`PostgresOrderStoreTest` runs the store against a real Postgres 18 that starts inside the test JVM, with no Docker. It restarts the backend on the same database and checks that orders, tokens, retries, the cap per number and payment expiry carry over, and that the database holds no token or checkout key. Two tests hold a row lock until a timeout fires, the driver's socket timeout after 2 seconds and Postgres's statement timeout after 1. The first run downloads the Postgres binaries.

`SilentConnectionTest` runs the network engine the app is built with against a server that stops answering. It checks that tracking reports offline with pings on, and stays "live" with them off.

## Quality audit

The December 2026 audit of user flows, UX and robustness is in [docs/quality/ux-audit-2026-12.md](docs/quality/ux-audit-2026-12.md), and the reusable prompt behind it is [docs/quality/audit-prompt.md](docs/quality/audit-prompt.md). The first pass added payment-request expiry, a required delivery address, cancelling a pending payment, reopening an order in progress, remembered checkout details, and Android 16 targeting.
The second pass covered each flow again, plus accessibility, large text, wide windows and missing requirements. It added the live order banner, a Pay button that explains what is wrong, an end state for an order the server lost, the cap on payment requests per number, keepalive pings, the adaptive menu, and the screen tests.

## Decisions

See [docs/adr](docs/adr/README.md).

## License

[MIT](LICENSE)
