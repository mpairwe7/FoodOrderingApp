# User-flow, UX and robustness audit: FoodOrderingApp

Review date: 10 December 2026. Method: [audit-prompt.md](audit-prompt.md). Every finding below points at code or a reproducible path; style preferences are left out.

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
| FOOD-10 | Checkout | The cart total comes from the cached menu; if a price changed, the customer first sees the new total in the MoMo prompt | `app/.../ui/cart/CartViewModel.kt:53` prices the cart locally with `Pricing.quote`, and `CartScreen.kt:106-108` shows that total | Medium | Informed consent to the charged amount | Show the server total and a "prices changed" notice before sending the prompt | 3 | Roadmap |
| FOOD-11 | Checkout | A payment that lands after expiry or cancellation is refused, but nothing refunds it | `shared/.../Order.kt:9`: PAYMENT_EXPIRED and CANCELLED are final, and no code path issues a refund | Medium | MoMo reconciliation guidance | Reconciliation job polling request status by X-Reference-Id, plus a refund path | 3 | Roadmap |
| FOOD-12 | Track | Status changes don't reach a closed app | Repro: place an order and close the app; nothing tells you when it is delivered. The only channel is the WebSocket in `shared/.../OrderTracker.kt:34` | Medium | Delivery notifications | FCM push for paid, out-for-delivery and delivered | 3 | Roadmap |
| FOOD-13 | Track | With a wrong token the tracker keeps reconnecting with backoff instead of stopping | `shared/.../OrderTracker.kt:39-66`: a refused socket ends the frame loop without a final status, so the loop backs off and reconnects | Low | Robust failure handling | Treat a refused socket (`CANNOT_ACCEPT`) as final | 3 | Roadmap |
| FOOD-14 | All | The Room 1→2 migration has no instrumented test (its SQL was checked against Room's exported schema) | `app/.../data/FoodDatabase.kt:142`, and there is no `app/src/androidTest` | Low | Tested migrations | `MigrationTestHelper` test using the exported schemas | 3 | Roadmap |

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

## Sources

- Google Play target API level: [developer.android.com](https://developer.android.com/google/play/requirements/target-sdk), [Play Console Help](https://support.google.com/googleplay/android-developer/answer/11926878)
- 16 KB page sizes: [developer.android.com](https://developer.android.com/guide/practices/page-sizes)
- Android 16 behaviour changes: [developer.android.com](https://developer.android.com/about/versions/16/behavior-changes-16)
- MTN MoMo API best practices: [momoapi.mtn.com](https://momoapi.mtn.com/content/html_widgets/j2w89.html)
- OWASP MASVS 2.1.0 and MASWE: [OWASP MAS](https://owasp.org/projects/mobile-application-security), [github.com/OWASP/masvs](https://github.com/OWASP/masvs)
- Offline-first data layer: [developer.android.com](https://developer.android.com/topic/architecture/data-layer/offline-first)
- Compose accessibility defaults and touch targets: [developer.android.com](https://developer.android.com/develop/ui/compose/accessibility/api-defaults), [Android Accessibility Help](https://support.google.com/accessibility/android/answer/7101858)
