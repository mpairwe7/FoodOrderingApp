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

| ID | Flow | Gap (as the customer experiences it) | Severity | Standard | Fix | Phase | Status |
|---|---|---|---|---|---|---|---|
| FOOD-01 | Checkout | If the MoMo prompt is never answered, or the payment callback is lost, the order waits for payment forever | Critical | MTN MoMo best practice: callbacks are sent once with no retry; cap how long a request is chased | Payment window (5 min) enforced on every read, plus a 30 s sweeper; late payments refused | 1 | Fixed |
| FOOD-02 | Checkout | No delivery address, so the rider can't know where to go | High | Core flow completeness | Required address or landmark, validated on the server and part of the idempotency fingerprint | 1 | Fixed |
| FOOD-03 | Track | Leaving the order screen loses the order; the access token lived only in navigation state | High | Offline-first: the local database is the source of truth | Orders saved in Room; "Track" banner on the menu while one is in progress | 1 | Fixed |
| FOOD-04 | Checkout | A payment request sent by mistake can't be withdrawn | High | Reversibility of pending actions | Cancel while awaiting payment (`POST /orders/{id}/cancel`, bearer token; 409 once paid) | 1 | Fixed |
| FOOD-05 | Checkout | Phone number retyped on every order | Medium | Input memory for likely re-entry | Last number and address suggested, stored on the phone only | 1 | Fixed |
| FOOD-06 | Checkout | App-side error messages were hard-coded English | Medium | Localisable UI text | Typed checkout problems mapped to string resources | 1 | Fixed |
| FOOD-07 | All | The database (order tokens, phone numbers, addresses) was eligible for cloud backup and device transfer | Medium | OWASP MASVS-STORAGE | Database excluded in `data_extraction_rules.xml` and `backup_rules.xml` | 2 | Fixed |
| FOOD-08 | All | Targeted API 35; Google Play requires API 36 for new apps and updates from 31 Aug 2026 | High | Google Play target API policy | compileSdk and targetSdk 36 | 2 | Fixed |
| FOOD-09 | Browse | Menu category titles weren't exposed as headings to screen readers | Low | WCAG 2.2 SC 1.3.1, 2.4.6 | `semantics { heading() }` | 1 | Fixed |
| FOOD-10 | Checkout | The cart total comes from the cached menu; if a price changed, the customer first sees the new total in the MoMo prompt | Medium | Informed consent to the charged amount | Show the server total and a "prices changed" notice before sending the prompt | 3 | Roadmap |
| FOOD-11 | Checkout | A payment that lands after expiry or cancellation is refused, but nothing refunds it | Medium | MoMo reconciliation guidance | Reconciliation job polling request status by X-Reference-Id, plus a refund path | 3 | Roadmap |
| FOOD-12 | Track | Status changes don't reach a closed app | Medium | Delivery notifications | FCM push for paid, out-for-delivery and delivered | 3 | Roadmap |
| FOOD-13 | Track | With a wrong token the tracker keeps reconnecting with backoff instead of stopping | Low | Robust failure handling | Treat a refused socket (`CANNOT_ACCEPT`) as final | 3 | Roadmap |
| FOOD-14 | All | The Room 1→2 migration has no instrumented test (its SQL was checked against Room's exported schema) | Low | Tested migrations | `MigrationTestHelper` test using the exported schemas | 3 | Roadmap |

## Phase results

**Phase 1.** Payment expiry, address, cancel, saved orders, remembered details, localised errors. Tests: 29 → 36, all passing, including payment expiry on read and by sweeper, refusing a late payment, cancel before and after payment, address validation, and the saved active order.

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
