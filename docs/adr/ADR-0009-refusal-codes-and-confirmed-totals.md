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

* `PlaceOrderRequest.expectedTotal` is the total on the Pay button. Older builds don't send it, and the server then places the order as before.
* The server prices the lines, then compares totals. A different total is refused with 422, code `PRICE_CHANGED` and the server's priced lines. No order is created and no prompt is sent, so the refusal doesn't count toward the cap per number ([ADR-0006](ADR-0006-cap-payment-requests-per-number.md)).
* A retry with a key that already placed an order returns that order before any check ([ADR-0001](ADR-0001-idempotent-mobile-money-checkout.md)). The expected total is not part of the request's fingerprint.
* The app gives the cart the server's prices and names (`Cart.reprice`). The total on screen changes, and the customer is asked to check it and tap Pay again. That tap sends the new total and places the order.
* `OrderProblem` keeps `reason`, which the app acts on, and `message`, in English, for logs and older builds. It gains `code`, `itemName` for a sold-out dish, and `lines` for a changed price. The app maps each code to a string resource. A code the app doesn't know reads as `OTHER`, because `FoodJson` sets `coerceInputValues`, and `OTHER` shows the server's message.
* A refusal of the number or the address is shown on that field and the field takes focus, as when the phone finds the problem itself.

A quote before paying would also show the new total, but it adds a round trip to every checkout on slow networks, and the price can still change between the quote and the order. Downloading the menu before paying has the same race and costs more data.
Translating on the server would need the server to know the customer's language. The app already keeps its text in string resources.

### Consequences

* Good, because for every build that sends the total, the amount in the prompt is the amount the customer saw.
* Good, because every refusal from this server is shown in the app's own words and can be translated with the rest of the app.
* Good, because older app builds work unchanged. They don't send the total, and they ignore the new keys in a refusal and show its message.
* Bad, because a price change costs the customer a second tap on Pay.
* Bad, because a new refusal reason is explained in the customer's language only after an app release. Until then the app shows the English message.
* Neutral, because if the phone can't save the new prices, for example on a full disk, the cart keeps the old ones and the next tap is refused the same way. The customer is never charged an amount they didn't see.

## Confirmation

`InMemoryFoodBackendTest` has a test for each refusal code. It also checks four things. A stale total is refused with the server's lines and creates no order. Such refusals don't use up the number's prompts. A matching total or no total places the order. A retry of a placed order returns it whatever total it carries.
`ProtocolTest` checks that an unknown code and a body without a code both read as `OTHER`. `CartTest` covers `reprice`. `ServerTest` checks that the codes and the priced lines arrive over HTTP.
`PlaceOrderUseCaseTest` checks that a changed price reprices the cart and the next tap places one order, and that a refused number becomes an error on the number field. `CartViewModelTest` checks that the total on screen changes to the server's. `ScreensTest` checks the sold-out text with the dish's name, the price-changed text, and the server's message for a code the app doesn't know.
A live run on Netty returned 422 with `PRICE_CHANGED` and the priced lines for a stale total, and 201 for the matching total.
