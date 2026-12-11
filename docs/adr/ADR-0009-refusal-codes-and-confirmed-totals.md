---
status: accepted
date: 2026-12-10
---

# ADR-0009: Refusals carry a code, and the server refuses a total the customer didn't see

## Context and Problem Statement

The app prices the cart from its saved copy of the menu. When the restaurant changes a price, the Pay button still shows the old total, and the first sign of the new one is the amount in the MoMo prompt. The customer approves with their PIN an amount the app never showed (FOOD-10).
When the server refuses an order, it explains why in an English sentence, and the app shows that sentence as written. The app's own messages are string resources that can be translated. The server's sentences can't (FOOD-41).
Both changes touch the body of `POST /orders` and its 4xx answer, and app builds already installed must keep working.

## Considered Options

For the total:

* Download the menu again before every payment
* Ask the server for a quote, show it, then pay
* Send the total the customer saw, and let the server refuse when its own total differs

For the reasons:

* Keep the English sentence and translate it on the server
* A code for each rule, with the text in the app

## Decision Outcome

Chosen options: "Send the total the customer saw, and let the server refuse when its own total differs" and "A code for each rule, with the text in the app".

* `PlaceOrderRequest.expectedTotal` is the total on the Pay button. The cart screen passes the total it shows to `PlaceOrderUseCase`, which sends it unchanged, so the total sent is always one the customer saw. Older builds don't send it, and the server then places the order as before.
* The server prices the lines, then compares totals. A different total is refused with 422, code `PRICE_CHANGED`, the server's priced lines and its quote (`PriceQuote`, the subtotal and delivery). No order is created and no prompt is sent, so the refusal doesn't count toward the cap per number ([ADR-0006](ADR-0006-cap-payment-requests-per-number.md)).
* A retry with a key that already placed an order returns that order before any check ([ADR-0001](ADR-0001-idempotent-mobile-money-checkout.md)). The expected total is not part of the request's fingerprint.
* The app gives the cart the server's prices and names (`Cart.reprice`). `CartViewModel` keeps the server's quote with the dish ids and quantities the server priced. While the cart holds the same dishes and quantities, the screen shows the server's subtotal, delivery and total, and Pay sends that total. A change to the cart brings back the app's own prices. The refusal names the new total, and the customer taps Pay to send a request for it.
* `OrderProblem` keeps `reason`, which the app acts on, and `message`, in English, for logs and older builds. It gains `code`, `itemName` for a sold-out dish, `itemId` for a sold-out dish or one no longer on the menu, and `lines` and `quote` for a changed price. The app maps each code to a string resource. It names a dish no longer on the menu from the cart line with that id, and uses the general text when the cart has none. A code the app doesn't know reads as `OTHER`, because `FoodJson` sets `coerceInputValues`, and `OTHER` shows the server's message. `coerceInputValues` also reads a JSON `null` as the field's default, so `"code": null` reads as `OTHER` too. The server never sends `null`, because it leaves out every field that holds its default.
* A refusal of the number or the address is shown on that field and the field takes focus, as when the phone finds the problem itself.

The delivery fee and the free-delivery threshold (`Pricing`) are built into the app. Without the server's quote, a change to either on the server would make every installed build send a total the server refuses. Repricing the lines would change nothing, because their prices already match, so every tap would be refused again. The long-term fix is for the server to send its pricing rule with the menu, so that the app prices the cart as the server does before the first tap. That is not built.

A quote before paying would also show the new total, but it adds a round trip to every checkout on slow networks, and the price can still change between the quote and the order. Downloading the menu before paying has the same race and costs more data.
Translating on the server would need the server to know the customer's language. The app already keeps its text in string resources.

### Consequences

* Good, because for every build that sends the total, the amount in the prompt is the amount the customer saw.
* Good, because every refusal from this server is shown in the app's own words and can be translated with the rest of the app.
* Good, because older app builds work unchanged. They don't send the total, and they ignore the new keys in a refusal and show its message.
* Bad, because a price change costs the customer a second tap on Pay.
* Bad, because while the server's delivery fee or threshold differs from the app's, every checkout costs a second tap. The app keeps the server's quote only while the cart screen is open, so leaving it and coming back costs another.
* Bad, because a new refusal reason is explained in the customer's language only after an app release. Until then the app shows the English message.
* Neutral, because if the phone can't save the new prices, for example on a full disk, the lines keep the old prices. The screen still shows the server's subtotal and total, and Pay sends that total. The customer is never charged an amount they didn't see.

## Confirmation

`InMemoryFoodBackendTest` has a test for each refusal code, and checks the dish's id for a dish no longer on the menu and a sold-out one. It also checks six things. A stale total is refused with the server's lines and quote and creates no order. A server whose delivery fee differs from the app's refuses the app's total with its own quote and accepts that quote's total. The total is checked before the cap per number. Such refusals don't use up the number's prompts. A matching total or no total places the order. A retry of a placed order returns it whatever total it carries.
`ProtocolTest` checks that an unknown code and a body without a code both read as `OTHER`. `CartTest` covers `reprice`. `ServerTest` checks that the codes, the priced lines and the quote arrive over HTTP.
`PlaceOrderUseCaseTest` checks that a changed price reprices the cart and the next tap places one order, that a refused number becomes an error on the number field, and that against a server with a different delivery fee the refusal carries the server's total and paying it places one order. `CartViewModelTest` checks that the total on screen changes to the server's, that no order exists after the refusal, that against a server with a different delivery fee the screen shows the server's quote and the next tap places one order, and that changing the cart brings back the app's own prices. `ScreensTest` checks the sold-out text with the dish's name, the price-changed text with the new total, a dish no longer on the menu named from the cart or described when the cart doesn't have it, and the server's message for a code the app doesn't know.
Mutation runs confirmed that the new tests fail when the server leaves out the quote or the dish's id, checks the cap before the total, or ignores its pricing rule. They also fail when the app sends its own total instead of the one on screen, ignores the server's quote or keeps it after the cart changes, and when the screen drops the new texts.
A live run on Netty returned 422 with `PRICE_CHANGED`, the priced lines and the quote for a stale total, and 201 for the matching total.
