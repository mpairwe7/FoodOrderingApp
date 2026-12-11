---
status: accepted
date: 2026-12-11
---

# ADR-0011: The phone keeps every order as a receipt, and each database migration has a test

## Context and Problem Statement

The phone saved each order's id, access token, status and total, so that an order in progress could be reopened from the menu. Nothing listed the orders. Once an order finished, the customer couldn't find it again, see what they had paid for, or find a way to contact the restaurant (FOOD-38).

When the server refused to track an order, `RemoteOrderRepository` kept the refusal in memory only. After each restart the menu offered that order again until the server refused it once more ([ADR-0007](ADR-0007-tracking-ends-on-refusal-and-detects-dead-connections.md)). Saving the refusal needed a new column. No migration had a test, and the schema of version 1 had never been exported (FOOD-14).

## Considered Options

For the receipt data:

* Keep the server's whole `Order` as JSON in one column
* Keep the lines in a table of their own
* Add two columns to `orders`, the lines as JSON and a refused flag

For the migration tests:

* Instrumented tests on an emulator
* Tests on the JVM with Robolectric and `room-testing`

## Decision Outcome

Chosen options: "Add two columns to `orders`, the lines as JSON and a refused flag", and "Tests on the JVM with Robolectric and `room-testing`".

Room version 3 adds `lines` and `refused` to `orders`. A `TypeConverter` writes the lines with `FoodJson`, and the column defaults to `[]`. `refused` defaults to 0. `MIGRATION_2_3` adds both columns with `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT`, and Room exports `3.json`.
The phone writes the lines whenever it inserts an order row. A status update changes only the status and version. An order saved before version 3 keeps its row with no lines, and its receipt says the items weren't kept on this phone.

When tracking ends with `ConnectionState.Refused`, `RemoteOrderRepository` sets `refused` through `FoodDao.markRefused`. If that write fails, or changes no row because the phone never saved the order, the repository keeps the id in memory for as long as the app runs. Unsaved orders already work this way.
`OrderRepository.history` lists every order newest first, including copies the phone holds only in memory. `activeOrder` is the newest order in it that is neither finished nor refused.

"Your orders" in the menu's top bar opens a list of receipts at reading width. Each receipt shows the reference, when the order was placed, its status in the order screen's words, each line with its price, the delivery fee and the total. The delivery fee is the total less the lines, because the server's subtotal is the sum of its lines.
A screen reader reads each receipt as one heading. An order that is neither finished nor refused has a Track button, named for screen readers with its reference. A refused order says the restaurant can't find it and asks the customer to quote the reference if money left their account.

The Gradle property `restaurantPhone` sets `BuildConfig.RESTAURANT_PHONE`, and the build refuses any character other than digits, spaces, `+`, `-` and brackets. When the number is set, the history and the order screen's not-found state show "Call the restaurant on" and the number. The button opens the dialler with `Intent.ACTION_DIAL`, so the app needs no call permission. The label carries the number because a tablet may have no dialler. The repository sets no number.

`1.json` was recreated from commit `14f015c`, the last commit with version 1 of `FoodDatabase.kt`. KSP ran in a temporary worktree at that commit with schema export turned on. The tables in `1.json` match that code, and three of them match `2.json` exactly.

`FoodDatabaseMigrationTest` runs `MigrationTestHelper` under Robolectric. The helper reads the schemas from assets. Robolectric gives unit tests the variant's merged assets and ignores the assets of the test source set, so the `debug` source set adds `app/schemas` as an assets folder.

Keeping the whole `Order` was rejected because it would store the payer's number and address once more for every order. It would also hold a second status and version that could disagree with the columns.
A table for the lines was rejected because the lines never change after the order is placed and nothing queries them. It would add a second write to every order.
Instrumented tests were rejected for now because CI starts no emulator. They are on the roadmap as FOOD-39.

### Consequences

* Good, because a finished order can be found again with what it cost, and a refused one tells the customer what to quote.
* Good, because a refusal survives a restart, so the menu stops offering an order the server has lost.
* Good, because CI migrates a database with rows in it from each earlier version on every push, and fails when the result doesn't match the exported schema.
* Good, because calling the restaurant needs no permission, and the customer still decides whether to call.
* Bad, because orders saved before version 3 have no lines, so their receipts show the total only.
* Bad, because the history keeps every order and has no limit. A receipt is a few hundred bytes.
* Bad, because the history doesn't move to a new phone. The database is excluded from backup and device transfer (FOOD-07).
* Bad, because the debug APK carries about 18 KB of schema JSON. Release builds don't include it.
* Bad, because after the next version change the tests see the new schema only from the second build. The debug assets are merged before KSP writes the new file.
* Bad, because the tests run on Robolectric's SQLite, not a phone's. The emulator tests in FOOD-39 would run them on a phone's SQLite.
* Bad, because the app offers no contact until the operator sets `restaurantPhone`.

## Confirmation

* `FoodDatabaseMigrationTest` writes rows with SQL into a version 1 or version 2 database and reads them back after migrating 1→2, 2→3, and 1→3 in one go. `runMigrationsAndValidate` checks each result against the exported schema. Two more cases open a version 1 and a version 2 database through `FoodDatabase.create`, the app's own builder. They read the rows through `FoodDao`, and check that a status update keeps the lines and that a refusal is saved.
  Dropping `NOT NULL DEFAULT ''` from `address` in `MIGRATION_1_2`, or giving `lines` the default `''` in `MIGRATION_2_3`, failed the validation. Leaving `MIGRATION_2_3` out of `FoodDatabase.create` failed both builder cases.
* `RemoteOrderRepositoryTest` checks that a placed order keeps its lines and delivery fee after a status update, and that a refusal holds for a new repository on the same database, as after a restart. It also checks that a refusal the phone couldn't write, or for an order it never saved, still hides the order while the app runs. Each test failed with its part of the change removed.
* `HistoryViewModelTest` checks that the list is unknown until the saved orders load, so the empty state can't show by mistake.
* `ScreensTest` renders the history at 200% text on a 320dp phone with every receipt and the Track button fully visible, and on a tablet at reading width. It covers the empty state, the call button and the dialler it opens, a refused receipt, a receipt without lines, and each receipt as one heading with a named Track button. It also covers the menu's button and the call button on the order screen. Each case failed against the code with its part removed. The 200% case also failed with the cart's old price row, which let a long dish name push the price off a receipt.
* Nothing here ran on a device. The dialler, and how TalkBack reads a receipt, wait for the emulator tests in FOOD-39.
