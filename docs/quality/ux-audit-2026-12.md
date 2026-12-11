# User-flow, UX and robustness audit: FoodOrderingApp

Review date: 10 December 2026. Method: [audit-prompt.md](audit-prompt.md). Every finding below points at code or a reproducible path; style preferences are left out.

The audit ran twice on that date. The first pass (FOOD-01 to FOOD-14) covered payments, data and platform targets. The [second pass](#second-pass) (FOOD-15 to FOOD-41) went through every flow again and added accessibility, large text, wide windows and missing requirements.

## Flow map

| Flow | Happy path | Ways it can end badly |
|---|---|---|
| Browse | Menu loads, saved copy shows offline | No saved copy and no network on first launch |
| Cart | Add, change quantities; cart survives restarts | Item sold out or repriced before checkout |
| Checkout | Address and number entered, Pay, prompt approved on phone | Invalid input, server refusal, dropped reply, prompt never answered, prompt declined, wrong cart after a dropped reply |
| Track | Live status until delivered | Socket drops, app killed, user leaves the screen, order cancelled or expired |

## Findings

Evidence for a fixed gap points at `main` before this work (commit 7562705), and for a roadmap gap at this branch. A reproduction is given where the gap is an absence rather than a line.

| ID | Flow | Gap (as the customer experiences it) | Evidence | Severity | Standard | Fix | Phase | Status |
|---|---|---|---|---|---|---|---|---|
| FOOD-01 | Checkout | If the MoMo prompt is never answered, or the payment callback is lost, the order waits for payment forever | `shared/.../Order.kt:33`: AWAITING_PAYMENT leaves only for PAID, PAYMENT_FAILED or CANCELLED, and only the payment callback moves it. Repro: start the server with `simulateKitchen = false`, place an order, and it stays AWAITING_PAYMENT | Critical | MTN MoMo best practice: callbacks are sent once with no retry; cap how long a request is chased | Payment window (5 min) enforced on every read, plus a 30 s sweeper; late payments refused | 1 | Fixed |
| FOOD-02 | Checkout | No delivery address, so the rider can't know where to go | `shared/.../Protocol.kt:17`: `PlaceOrderRequest` has no address field | High | Core flow completeness | Required address or landmark, validated on the server and part of the idempotency fingerprint | 1 | Fixed |
| FOOD-03 | Track | Leaving the order screen loses the order; the access token lived only in navigation state | `app/.../ui/FoodNavHost.kt:21,34`: the order id and token exist only in the `Destination.Order` route. Repro: place an order, press back to the menu, and there is no way back to it | High | Offline-first: the local database is the source of truth | Orders saved in Room; "Track" banner on the menu while one is in progress | 1 | Fixed |
| FOOD-04 | Checkout | A payment request sent by mistake can't be withdrawn | `shared/.../Order.kt:33` allows CANCELLED, but no route reaches it: `server/.../Application.kt:58` onwards has no cancel endpoint and the order screen no cancel button | High | Reversibility of pending actions | Cancel while awaiting payment (`POST /orders/{id}/cancel`, bearer token; 409 once paid) | 1 | Fixed |
| FOOD-05 | Checkout | Phone number retyped on every order | `app/.../ui/cart/CartViewModel.kt:23`: the phone field always starts empty | Medium | Input memory for likely re-entry | Last number and address suggested, stored on the phone only | 1 | Fixed |
| FOOD-06 | Checkout | App-side error messages were hard-coded English | `app/.../domain/PlaceOrderUseCase.kt:32,34`: English strings returned from the domain layer | Medium | Localisable UI text | Typed checkout problems mapped to string resources | 1 | Fixed |
| FOOD-07 | All | The database was eligible for cloud backup and device transfer. This work adds order tokens, phone numbers and addresses to it, so the exclusion ships with them | `app/src/main/AndroidManifest.xml:6`: `<application>` sets neither `dataExtractionRules` nor `fullBackupContent`, so Android's default backs up `food.db` | Medium | OWASP MASVS-STORAGE | Database excluded in `data_extraction_rules.xml` and `backup_rules.xml` | 2 | Fixed |
| FOOD-08 | All | Targeted API 35; Google Play requires API 36 for new apps and updates from 31 Aug 2026 | `app/build.gradle.kts:16`: `targetSdk = 35` | High | Google Play target API policy | compileSdk and targetSdk 36 | 2 | Fixed |
| FOOD-09 | Browse | Menu category titles weren't exposed as headings to screen readers | `app/.../ui/menu/MenuScreen.kt:97-100`: category titles are plain `Text` with no heading semantics | Low | WCAG 2.2 SC 1.3.1, 2.4.6 | `semantics { heading() }` | 1 | Fixed |
| FOOD-10 | Checkout | The cart total comes from the cached menu; if a price changed, the customer first sees the new total in the MoMo prompt | `app/.../ui/cart/CartViewModel.kt:53` prices the cart locally with `Pricing.quote`, and `CartScreen.kt:106-108` shows that total | Medium | Informed consent to the charged amount | The app sends the total on screen. The server refuses a different total before any prompt and sends its prices and its quote. The cart takes the prices, the screen shows the server's total while the cart holds what the server priced, and the customer pays that total ([ADR-0009](../adr/ADR-0009-refusal-codes-and-confirmed-totals.md)). A delivery fee that differs between server and app costs one refused tap, not every tap | 3 | Fixed. `InMemoryFoodBackendTest.aTotalTheServerNoLongerChargesIsRefusedWithItsPricesAndSendsNoPrompt` and five more, `CartTest.repricingTakesTheServersPriceAndNameAndLeavesOtherLinesAlone`, `PlaceOrderUseCaseTest`, `CartViewModelTest`, `ScreensTest`, `ServerTest`, live run |
| FOOD-11 | Checkout | A payment that lands after expiry or cancellation is refused, but nothing refunds it | `shared/.../Order.kt:9`: PAYMENT_EXPIRED and CANCELLED are final, and no code path issues a refund | Medium | MoMo reconciliation guidance | Reconciliation job polling request status by X-Reference-Id, plus a refund path | 3 | Roadmap. The second pass reworded the message so it no longer promises that no money was taken (FOOD-32) |
| FOOD-12 | Track | Status changes don't reach a closed app | Repro: place an order and close the app; nothing tells you when it is delivered. The only channel is the WebSocket in `shared/.../OrderTracker.kt:34` | Medium | Delivery notifications | FCM push for paid, out-for-delivery and delivered | 3 | Roadmap |
| FOOD-13 | Track | With a wrong token the tracker keeps reconnecting with backoff instead of stopping | `shared/.../OrderTracker.kt:39-66`: a refused socket ends the frame loop without a final status, so the loop backs off and reconnects | Low | Robust failure handling | Treat a refused socket (`CANNOT_ACCEPT`) as final | 3 | Fixed in the second pass (FOOD-17) |
| FOOD-14 | All | The Room 1→2 migration has no instrumented test (its SQL was checked against Room's exported schema) | `app/.../data/FoodDatabase.kt:142`, and there is no `app/src/androidTest`. The gap is closed by tests that run on the JVM | Low | Tested migrations | `MigrationTestHelper` test using the exported schemas | 3 | Fixed. `FoodDatabaseMigrationTest` migrates 1→2, 2→3 and 1→3 with rows in the tables and validates each against the exported schema. Two cases open old databases through `FoodDatabase.create`. `1.json` was recreated from commit 14f015c ([ADR-0011](../adr/ADR-0011-order-history-and-tested-migrations.md)). The tests run with Robolectric, not on a device (FOOD-39) |

## Phase results

**Phase 1.** Payment expiry, address, cancel, saved orders, remembered details, localised errors. Tests: 29 → 36, all passing, including payment expiry on read and by sweeper, refusing a late payment, cancel before and after payment, address validation, and the saved active order.

**Review hardening.** Code review of this work found four more robustness gaps, now fixed with a test each (36 → 40):
- A failure to save checkout details after payment could retry with a new key and place a second order. More generally, once the server accepts an order, a failure to save anything on the phone no longer reaches the retry loop: the customer goes on to track the order, and no second order is placed.
- A late cancel reply could overwrite a newer saved status; saved statuses now carry the server's version.
- A failed status write could end live tracking.
- More than 64 changes at once could drop an order's final status from the server's shared update buffer; each order now keeps its own latest state.

**Phase 2.** API 36 and backup exclusions. Lint: 0 errors. The release APK's only native library (Compose graphics path) is 16 KB aligned on every ABI (`zipalign -c -P 16`).

## Phase 3 roadmap

FOOD-10 to FOOD-14 above, plus: Compose UI and screenshot tests for the three screens, Baseline Profiles for cold start on low-end phones, a real MTN MoMo and Airtel Money integration (server-generated UUID v4 X-Reference-Id, callback source validation, status polling and reconciliation), persistent server storage, and Luganda and Swahili translations. Each was deferred because it needs infrastructure or accounts the demo doesn't have.

Persistent server storage is done. With `DATABASE_URL` set, the server keeps orders, checkout key hashes and token hashes in Postgres, such as Neon, and loads them when it starts ([ADR-0010](../adr/ADR-0010-orders-stored-in-postgres.md)).

## Sources

- Google Play target API level: [developer.android.com](https://developer.android.com/google/play/requirements/target-sdk), [Play Console Help](https://support.google.com/googleplay/android-developer/answer/11926878)
- 16 KB page sizes: [developer.android.com](https://developer.android.com/guide/practices/page-sizes)
- Android 16 behaviour changes: [developer.android.com](https://developer.android.com/about/versions/16/behavior-changes-16)
- MTN MoMo API best practices: [momoapi.mtn.com](https://momoapi.mtn.com/content/html_widgets/j2w89.html)
- OWASP MASVS 2.1.0 and MASWE: [OWASP MAS](https://owasp.org/projects/mobile-application-security), [github.com/OWASP/masvs](https://github.com/OWASP/masvs)
- Offline-first data layer: [developer.android.com](https://developer.android.com/topic/architecture/data-layer/offline-first)
- Compose accessibility defaults and touch targets: [developer.android.com](https://developer.android.com/develop/ui/compose/accessibility/api-defaults), [Android Accessibility Help](https://support.google.com/accessibility/android/answer/7101858)

## Second pass

The first pass read the code. This pass also renders the screens in tests and runs the real server. The tests use a 320dp phone at normal and 200% text, and a 1000dp tablet at normal text. Evidence points at commit `ca35bcf`, the branch before this pass.

### Flow map, second pass

| Flow | State lives in | New ways it ended badly |
|---|---|---|
| Browse | Room (menu), memory (refresh state) | "View cart" pushed off the screen at large text. Freshness line cut off. A copy saved days ago shown with a time only |
| Cart | Room | "+" did nothing at the limit of 20 |
| Checkout | Memory (typed details), Room (key, last details) | Pay greyed out with no reason given. Typed details lost when Android killed the app. Unlimited prompts to any number. No deadline shown |
| Track | Room (id, token, status), server | Banner on the menu showed an old status. An order opened offline showed only a spinner. An order the server lost reconnected forever. A dead connection still said "Live updates". After a failed payment the cart was empty |

### Findings, second pass

| ID | Flow | Gap (as the customer experiences it) | Evidence | Severity | Standard | Fix | Phase | Status |
|---|---|---|---|---|---|---|---|---|
| FOOD-15 | Track | The "Your order" banner on the menu keeps the status from when the order screen was last open. It can say "Approve the payment on your phone" after the food is delivered, which invites a second order | `app/.../ui/menu/MenuViewModel.kt:34` only reads the saved order. `app/.../data/Repositories.kt:92` saves a status only while `track` is collected, and only the order screen collected it | High | Offline-first: the saved copy must be kept current | The menu tracks the active order while it is on screen | 1 | Fixed. `MenuViewModelTest` |
| FOOD-16 | Checkout | With a number the app doesn't recognise, or a short address, Pay is greyed out and nothing says why. The messages written for those cases could never appear | `app/.../ui/cart/CartViewModel.kt:46`: `canPay` needs a valid number and address. `CartScreen.kt:180` | High | WCAG 2.2 SC 3.3.1, 3.3.3. GOV.UK: avoid disabled buttons | Pay works whenever the cart has items. The problem appears under its own field, and that field takes focus | 1 | Fixed. `CartViewModelTest`, `ScreensTest`. Focus and speech not checked on a device (FOOD-39) |
| FOOD-17 | Track | Opening an order with no connection shows a bare spinner and no visible way back. If the server no longer has the order, the app reconnects forever and the menu offers that order forever | `app/.../ui/order/OrderScreen.kt:61-66`. `shared/.../OrderTracker.kt:39-66`. `app/.../data/Repositories.kt:81-86` | High | Every screen needs an error and an offline state | Connection state shown while waiting. Back arrow. Close code 1003 ends tracking, the screen says so with a reference to quote, and the menu stops offering the order. The saved copy is kept | 1 | Fixed. Closes FOOD-13. `ServerTest`, `RemoteOrderRepositoryTest`, `ScreensTest`. The refusal is saved with the order and survives a restart since FOOD-14 ([ADR-0011](../adr/ADR-0011-order-history-and-tested-migrations.md)) |
| FOOD-18 | Checkout | Anyone can make the server send payment prompts to any phone number, without limit | `server/.../Application.kt:69` needs no account. `shared/.../InMemoryFoodBackend.kt:77` has no limit | High | OWASP API Security Top 10 2023, API6. GSMA mobile money API guidelines, BP_VALI_6 | A number gets at most three requests per payment window, counting cancelled and paid ones ([ADR-0006](../adr/ADR-0006-cap-payment-requests-per-number.md)) | 1 | Mitigated. `InMemoryFoodBackendTest`, live run. Proof of number ownership is FOOD-36 |
| FOOD-19 | Track | When the network drops without a goodbye, the screen keeps saying "Live updates". The server keeps the dead socket | `shared/.../FoodApi.kt:66`, `server/.../Application.kt:52` and `app/.../FoodApp.kt:33` configure no pings | Medium | Ktor client docs: plugin pings don't apply to OkHttp. OkHttp `pingInterval` | Pings every 15 seconds from both ends ([ADR-0007](../adr/ADR-0007-tracking-ends-on-refusal-and-detects-dead-connections.md)) | 1 | Fixed. `SilentConnectionTest` for the phone, a live run for the server |
| FOOD-20 | Browse | At large text the cart summary takes the whole bar and "View cart" is pushed off the screen. The cart can't be opened | `app/.../ui/menu/MenuScreen.kt:201-202`. `ScreensTest` failed with "The component is not displayed" | High | WCAG 2.2 SC 1.4.4. Android supports 200% text | The summary takes the space the button leaves, and wraps | 2 | Fixed. `ScreensTest` |
| FOOD-21 | Browse | The line that says the menu is offline or up to date sits in a fixed-height bar and is cut off at large text. A screen reader isn't told when it changes | `MenuScreen.kt:78-81` | Medium | WCAG 2.2 SC 1.4.4, 4.1.3 | The line moved under the bar and is a polite live region | 2 | Fixed. `ScreensTest` |
| FOOD-22 | Track | Finished and waiting steps differ only by colour, and a screen reader hears five identical steps | `OrderScreen.kt:111-124` | Medium | WCAG 2.2 SC 1.4.1, 1.3.1, 1.4.11 | A tick against an empty ring, and a spoken "Done" or "Not yet" | 2 | Fixed. `ScreensTest` |
| FOOD-23 | Checkout, Track | While the request is sent, Pay shows only a spinner and has no name. A failed cancel isn't spoken | `CartScreen.kt:181-182`. `OrderScreen.kt:95` | Medium | WCAG 2.2 SC 4.1.2, 4.1.3 | The button says "Sending the payment request…". The cancel error is a live region | 2 | Fixed. `ScreensTest` |
| FOOD-24 | Checkout | The phone and address fields don't say what they are for, so autofill can't offer the customer's details | `CartScreen.kt:146-170` | Low | WCAG 2.2 SC 1.3.5. Compose `ContentType` | `ContentType.PhoneNumber` and `ContentType.AddressStreet` | 2 | Fixed. `ScreensTest` |
| FOOD-25 | Browse | Every add button is called "Add" | `MenuScreen.kt:171` | Low | WCAG 2.2 SC 2.4.6 | "Add one Rolex" | 2 | Fixed. `ScreensTest` |
| FOOD-26 | All | On a tablet, a foldable, a phone held sideways or a desktop window, one column stretches across the whole width. In landscape, content can sit under the camera cutout | `MenuScreen.kt:104`, `CartScreen.kt:101`. Material 3 1.3.2's default insets cover the system bars only | Medium | Adaptive app quality guidelines, Tier 2. Compose cutout guidance | The menu is a grid of two or three columns. Forms stop at 600dp. Every screen uses system-bar and cutout insets | 2 | Fixed for width (`ScreensTest`). The cutout is not checked on a device (FOOD-39) |
| FOOD-27 | All | In dark theme the app flashes white while it starts | `app/src/main/res/values/themes.xml:2` is light only | Low | Dark theme guidance | A night variant of the window theme | 2 | Fixed, not checked on a device (FOOD-39) |
| FOOD-28 | Checkout | A phone number and address typed for the first time are lost if Android kills the app in the background | `CartViewModel.kt:50` keeps them in memory only | Medium | Adaptive app quality, Tier 3: state is kept | Typed details are kept in `SavedStateHandle` | 3 | Fixed. `CartViewModelTest` |
| FOOD-29 | Track | After a declined, expired or cancelled payment the cart is empty, so the order must be built again. A cancel can't be undone | `app/.../domain/PlaceOrderUseCase.kt:67`. `OrderScreen.kt:78-85` | Medium | Recoverable errors, reversible actions | "Put these items back in the cart" | 3 | Fixed. `CartTest`, `RemoteOrderRepositoryTest`, `ScreensTest` |
| FOOD-30 | Checkout | The customer isn't told how long they have to approve the prompt | `shared/.../Order.kt:16-27` carries no deadline | Medium | WCAG 2.2 SC 2.2.1: a time limit must be known | `Order.payBy`, shown as "Approve it by 10:45" | 3 | Fixed. `InMemoryFoodBackendTest`, `ScreensTest` |
| FOOD-31 | Browse | An offline menu saved days ago says only "saved at 10:45" | `MenuScreen.kt:148` | Low | Misleading freshness | The date is shown when the copy isn't from today | 3 | Fixed, by reading the code only |
| FOOD-32 | Track | There is no order reference to quote to the restaurant. "No money was taken" is stated as fact, although a late payment is possible (FOOD-11) | `OrderScreen.kt:99-101`. `strings.xml:51` | Low | Truthful status messages | A short reference is shown. The message now says to decline a prompt that still appears | 3 | Fixed. `ScreensTest` |
| FOOD-33 | Server | Netty 4.2.2 (through Ktor 3.2.3) and logback 1.5.18 have published advisories, including HTTP request smuggling | `gradle/libs.versions.toml:7-8` | High | GHSA-fghv-69vj-qj49, GHSA-4mp9-239f-g9hg, CVE-2025-11226 and others | Netty 4.2.22 through its BOM, logback 1.6.8 | 3 | Fixed. Live run on the new versions |
| FOOD-34 | Cart | "+" does nothing at 20 and doesn't say so | `MenuScreen.kt:187`. `CartScreen.kt:127` | Low | WCAG 2.2 SC 4.1.2 | "+" is disabled at the limit | 2 | Fixed, by reading the code only |
| FOOD-35 | All | The app has no launcher icon | Lint: `MissingApplicationIcon`, `AndroidManifest.xml:6` | Medium | Google Play listing | An adaptive icon with a themed layer | 3 | Roadmap. Needs the restaurant's artwork |
| FOOD-36 | Checkout | Three prompts per payment window can still be sent to a stranger's number, and doing so keeps its owner from ordering with it | [ADR-0006](../adr/ADR-0006-cap-payment-requests-per-number.md) | Medium | OWASP API6:2023 | A one-time code or Play Integrity, and rate limiting at the edge | 3 | Roadmap. The edge limit is in place. It allows 30 order requests a minute per client address once `TRUSTED_PROXY_HOPS` is set ([ADR-0006](../adr/ADR-0006-cap-payment-requests-per-number.md)). The client address is the first `X-Forwarded-For` entry the platform's proxies appended, read across every header line, with any port dropped. `ServerTest`, `PlaceOrderUseCaseTest`, live run. It doesn't stop the lockout. A one-time code or Play Integrity still needs an SMS provider or Play Console |
| FOOD-37 | Checkout | Nothing tells the customer what their number and address are used for | No notice or policy link in `CartScreen.kt` | Medium | Google Play user data policy. Uganda Data Protection and Privacy Act 2019 | A short notice and a policy link at checkout | 3 | Partly fixed. A note under Pay says what the number and address are used for, that the restaurant keeps both with the order, and that the phone remembers them. `ScreensTest` checks it at 200% text. The policy link waits for a policy URL |
| FOOD-38 | Track | A finished order can't be found again, and the app gives no way to contact the restaurant | No history screen. `FoodDao.observeOrders` is used only for the banner | Medium | Receipts for payments | Order history, receipts and a contact number | 3 | Fixed. "Your orders" lists every order as a receipt with its lines, delivery and total, and a refused order says to quote its reference. "Call the restaurant" opens the dialler when the build sets `restaurantPhone` ([ADR-0011](../adr/ADR-0011-order-history-and-tested-migrations.md)). `ScreensTest`, `HistoryViewModelTest`, `RemoteOrderRepositoryTest`, `FoodDatabaseMigrationTest`. Orders saved before this change have no lines. The repository sets no number |
| FOOD-39 | All | Some behaviour can only be checked on a device | [ADR-0008](../adr/ADR-0008-screen-tests-on-the-jvm.md) | Medium | Android accessibility testing guidance | TalkBack, Accessibility Test Framework checks, the cutout, the keyboard and the dark launch on an emulator in CI | 3 | Roadmap. Needs an emulator in CI |
| FOOD-40 | All | The Compose BOM (2025.06.01), Navigation (2.9.0) and Ktor (3.2.3) are behind 2026.12.00, 2.10.2 and 3.6.2. Android 17 (API 37) removes the large-screen opt-out, which this app does not use | `gradle/libs.versions.toml` | Low | Current stable releases | Upgrade with device checks, because Material 3 1.5 changes default insets | 3 | Roadmap. Needs FOOD-39 first |
| FOOD-41 | Checkout | When the restaurant refuses an order, its reason is shown in English as the server wrote it | `CartScreen.kt:202`, `InMemoryFoodBackend.kt:92-102` | Low | Localisable UI text | Reason codes from the server, text in the app. A code the app doesn't know shows the server's message ([ADR-0009](../adr/ADR-0009-refusal-codes-and-confirmed-totals.md)) | 3 | Fixed. `InMemoryFoodBackendTest` has a test per code. `ProtocolTest`, `ServerTest`, `PlaceOrderUseCaseTest`, `ScreensTest`. The text is English until the translations on the Phase 3 roadmap |

### Phase results, second pass

**Phase 1: flows that misled or stranded the customer (FOOD-15 to FOOD-19).** The live banner, a Pay button that explains, an end state for a lost order, the cap on waiting requests, and pings.

**Phase 2: accessibility, large text and wide windows (FOOD-20 to FOOD-27, FOOD-34).** Each fix has a `ScreensTest` case unless the table says otherwise. Ten of the first eleven cases failed against the code before the fixes.

**Phase 3: missing requirements and the server's dependencies (FOOD-28 to FOOD-33).** Typed details kept, order again, the approval deadline, the order reference, and patched Netty and logback.

**Review hardening.** An independent review of this pass found eight problems, all fixed before the work was committed:
- The cap counted only requests still waiting, so placing three, cancelling three and repeating got past it. It now counts every request sent to the number in the window.
- A refused order's saved copy was deleted, which destroyed the only record of an order that may have been paid for. The copy is now kept and the refused screen shows its reference.
- A double tap on "Put these items back in the cart" added everything twice.
- After a refusal the order screen still offered Cancel, which could only fail.
- Dishes showed through the freshness line while scrolling under it.
- Editing only the address and then losing the app blanked the suggested phone number.
- Putting a line back replaced the cart's current price with the old order's price.
- Three tests claimed more than they checked. The refused-tracking test could hang instead of failing, the silent-connection test did not use the app's own engine, and only the menu was rendered at 200% text.

The automated review of the pushed commits then found eight more, each fixed with a test that fails without the fix:
- If the cart could not be emptied after an order, the key was still replaced, so paying again placed a second order. If the key could not be replaced, the same cart rebuilt later brought back the old order. The cart and the key now change in one transaction ([ADR-0001](../adr/ADR-0001-idempotent-mobile-money-checkout.md)).
- The menu banner preferred the saved copy of an order over a newer copy the phone could not save, so it could show an old status.
- A newer order the phone could not save was offered behind an older saved one.
- An older reply that saved successfully discarded a newer status the phone was holding.
- A failure to save the cart on "Put these items back in the cart" crashed the app and left the button dead. It now shows a message and can be tried again.
- Two fields the customer had emptied were refilled with last time's details after the app was killed.
- This record said the tablet was tested at 200% text. It is tested at normal text.
- The silent-connection test passed even if tracking never connected. It now requires Connecting, then Live.

A background security check flagged the request cap as a way to lock a number out. That is a known cost of the cap, and ADR-0006 records why it was accepted.

Verification on 10 December 2026:

| Check | Result |
|---|---|
| `./gradlew :shared:jvmTest :server:test :app:testDebugUnitTest` | 78 tests, 0 failed (21 shared, 7 server, 50 app). 43 before this pass |
| `ScreensTest` against the code before the fixes | 10 of its first 11 cases failed, each for the gap it names |
| `:app:lintDebug` | 0 errors, 3 warnings. The same three as before: two plural suggestions and the missing icon (FOOD-35) |
| `:app:assembleRelease` (minified) | Builds. The APK is 1.65 MB, 20 KB more than before |
| The real server on Netty 4.2.22 and logback 1.6.8, driven over HTTP and raw WebSockets | 10 of 10 checks: the menu, the cap and its 422, an idempotent retry, close code 1003 for a wrong token, a ping after 15 seconds, tracking to delivery, cancel. No errors in the server log |

Not checked: anything on a phone or emulator. This machine has no system image, so TalkBack, the camera cutout, the keyboard, the dark launch and the tablet layout on real hardware are untested (FOOD-39). The shared module's iOS tests run only in CI on macOS.

### Sources, second pass

All read on 10 December 2026.

- Google Play target API level, API 36 from 31 August 2026, no later deadline announced: [Play Console Help](https://support.google.com/googleplay/android-developer/answer/11926878)
- Android 16 and Android 17 behaviour changes for large screens, edge-to-edge and predictive back: [Android 16](https://developer.android.com/about/versions/16/behavior-changes-16), [Android 17](https://developer.android.com/about/versions/17/changes/ff-restrictions-ignored)
- Adaptive app quality guidelines: [overview](https://developer.android.com/docs/quality-guidelines/adaptive-app-quality), [Tier 3](https://developer.android.com/docs/quality-guidelines/adaptive-app-quality/tier-3), [Tier 2](https://developer.android.com/docs/quality-guidelines/adaptive-app-quality/tier-2)
- Display cutouts and insets in Compose: [cutouts](https://developer.android.com/develop/ui/compose/system/cutouts), [insets](https://developer.android.com/develop/ui/compose/system/insets)
- WCAG 2.2, W3C Recommendation of 12 December 2024, still the current version: [w3.org/TR/WCAG22](https://www.w3.org/TR/WCAG22/). Guidance for mobile apps is a draft note: [WCAG2Mobile](https://www.w3.org/TR/wcag2mobile-22/)
- Touch targets and 200% text: [Android accessibility](https://developer.android.com/guide/topics/ui/accessibility/apps), [Android 14 font scaling](https://developer.android.com/about/versions/14/features)
- Autofill purposes in Compose: [developer.android.com](https://developer.android.com/develop/ui/compose/text/autofill)
- Disabled buttons: [GOV.UK Design System](https://design-system.service.gov.uk/components/button/), [Nielsen Norman Group](https://www.nngroup.com/videos/why-disabled-buttons-hurt-ux-and-how-to-fix-them/). NN/g says to use them sparingly and explain why. It does not say to remove them
- WebSocket pings: [Ktor client](https://ktor.io/docs/client-websockets.html), [Ktor server](https://ktor.io/docs/server-websockets.html)
- OWASP API Security Top 10 2023: [api-security.owasp.org](https://api-security.owasp.org/editions/2023/en/0x11-t10). MASVS 2.1.0 is still the latest: [github.com/OWASP/masvs](https://github.com/OWASP/masvs/releases)
- Compose tests on the JVM: [developer.android.com](https://developer.android.com/training/testing/local-tests/robolectric), [Robolectric compatibility](https://robolectric.org/compatibility_table/)
- Advisories: [logback news](https://logback.qos.ch/news.html) and the GitHub advisories named in FOOD-33

No published guidance from MTN or Airtel on who may trigger a payment prompt could be found. FOOD-18 rests on OWASP and GSMA.
