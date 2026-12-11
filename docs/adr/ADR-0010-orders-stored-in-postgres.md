---
status: accepted
date: 2026-12-10
---

# ADR-0010: Orders are kept in Postgres, such as Neon, and access tokens only as hashes

## Context and Problem Statement

The server kept every order in memory. A restart or a deploy lost all orders, their access tokens and the checkout keys.
A customer then could not track an order they had paid for, and a retry of a checkout whose reply was lost placed a second order, which ADR-0001 exists to prevent.
A restart also reset the cap on payment requests per number ([ADR-0006](ADR-0006-cap-payment-requests-per-number.md)), so restarting the server gave every number three more prompts.
The audit listed persistent server storage on its Phase 3 roadmap. The owner asked for Neon instead of Firebase.

## Considered Options

* Keep orders in memory only
* A Postgres store behind the ordering rules, such as a Neon database
* Firebase or Firestore

## Decision Outcome

Chosen option: "A Postgres store behind the ordering rules, such as a Neon database".

`InMemoryFoodBackend` keeps the ordering rules and the in-memory state it serves from. It writes every change to an `OrderStore` first, under the same lock. That covers a new order with its checkout key hash, a status move, a lazy payment expiry, and a token issued by a retry. If the write fails, nothing changes in memory and the error reaches the caller. The HTTP call fails, and the app retries with the same idempotency key. At startup the server loads every stored order before it serves.

A write can also land in the database while its reply is lost. The backend then reads the store instead of trusting memory:

* After a failed insert, it looks the checkout up by its key hash. If the store holds the order this call inserted, the call answers as if the insert had succeeded. If it holds an order an earlier call inserted, the backend takes that order and answers as for a retry. The same items, payer and address get the order with a new token, and anything else gets `KEY_REUSED`. If the store holds nothing, or can't be read, the error reaches the caller.
* After a failed status change, it reads the order back. If the store holds the version this change wrote, or a later one, the backend takes the stored order. A caller that asked for another status gets the stored state instead. A cancel then gets "too late", and the kitchen's step gets nothing. Otherwise the error reaches the caller.
* A statement that started runs to the end, and its result reaches the backend even if the HTTP call was cancelled meanwhile.
* The payment sweeper tries every overdue order even when one of them fails, and then reports the first failure. The demo kitchen tries a step again after a store error.

The default store keeps nothing, so the app's tests and the demo without a database are unchanged. When `DATABASE_URL` is set, the server uses `PostgresOrderStore`:

* One table, `orders`, created at startup if it is missing. `body` holds the order as JSON and is what the server loads. `payer`, `status`, `version`, `updated_at` and `pay_by` repeat fields for queries. `idempotency_key_hash` holds the SHA-256 hash of the checkout key and is unique, so a checkout key can never belong to two orders. `fingerprint` holds the items, payer and address the checkout sent.
* A status change is `UPDATE ... WHERE id = ? AND version = ?` with the version it replaces, and fails if no row changed.
* A row whose `body` can't be decoded stops the load, so the server doesn't start. The error names the order and nothing else, because the decoder's own message quotes the JSON, with the payer's number and address.
* Postgres can't store a zero byte in text, and pgJDBC refuses one. So a delivery address with a control character is refused with 422 and the `ADDRESS` code, in the app and on the server, instead of failing the insert with a 500. Line breaks and tabs still become spaces.
* JDBC runs on `Dispatchers.IO` through a HikariCP pool of at most 4 connections. The backend's lock lets one store call run at a time, so the pool lends one connection at a time. Idle connections close after 60 seconds, so a Neon database with no traffic can suspend. Neon suspends after 5 idle minutes and drops idle connections, and the first query after that waits a few hundred milliseconds for the database to wake. Hikari tests a connection that sat idle before lending it, and waits at most 5 seconds for a connection.
* pgJDBC waits forever for a reply by default. A call that never returned would hold the backend's lock, and every order request would wait behind it. So pgJDBC's `socketTimeout` is 30 seconds, and `tcpKeepAlive` is on.
* `GET /health` answers 503 when the backend's lock isn't free within 5 seconds, so a platform that restarts an unhealthy server restarts this one. It also fails while store calls wait out their timeouts, as when the database is unreachable. A restarted server loads the orders before it serves, so it doesn't serve until the database answers.
* `DATABASE_URL` takes the string Neon gives, `postgresql://user:password@host/db?sslmode=require&channel_binding=require`. pgJDBC doesn't read that form, so the server turns it into a `jdbc:postgresql://` URL and passes the user and password apart. It renames `channel_binding` to pgJDBC's `channelBinding`, because pgJDBC ignores the libpq name. pgJDBC 42.7 defaults `channelBinding` to `prefer`, so without the rename it would use channel binding when the server offers it, but would not require it. A `jdbc:postgresql://` URL is used as it is. No log line or error message contains the URL, and the settings' `toString` hides a `password` in it.

Run one instance, and deploy by stopping the old instance before starting the new one, as Kubernetes's `Recreate` strategy does. A new instance loads the orders once, when it starts. An order the old instance takes after that is unknown to the new one, so the customer can't read or track it there.

Which Neon connection string to use is a judgment, not a measurement, and it departs from Neon's default. Neon's guides say to use the pooled string by default, and the direct one for work that needs a single continuous session ([choosing a connection](https://neon.com/docs/connect/choose-connection), [connection pooling](https://neon.com/docs/connect/connection-pooling)). We recommend the direct string for this server. It is one long-running process that keeps its own pool of at most four connections, so PgBouncer would add a hop and save no connections. The pooled string, with `-pooler` in the host, also works. The store runs single statements, and Neon's PgBouncer runs in transaction mode and supports the protocol-level prepared statements pgJDBC uses. Use it when several processes share the database.

After a restart, the demo kitchen carries each unfinished order on from its stored status, so it still reaches delivery. A payment request still waiting is answered again by the demo rules for its number, unless its window has passed, in which case the order expires as before ([ADR-0005](ADR-0005-payment-request-expiry.md)). A real MTN or Airtel callback is sent once, so one that arrives while the server is down is lost. The reconciliation on the roadmap (FOOD-11) covers that.

Access tokens and checkout keys are kept only as SHA-256 hashes, in memory and in the database. A security review of this change prompted that. Stored as issued, a token in a backup or behind a read-only database role would let the reader act as the customer through the API, by tracking the order or cancelling a payment request still waiting. Reading the data should not grant that.
A hash can't be given back, so a retry of an accepted checkout no longer returns the first token. It issues a new one, stores its hash with the order before the reply, and returns it. Every token issued for the order keeps working. The customer who lost the first reply gets a working token.
A retry needs the checkout's random key and the same items, payer and address ([ADR-0004](ADR-0004-per-order-access-tokens.md)). The items, payer and address are in the row, so a stored key would let the reader replay the checkout and get a working token. The row holds only the key's hash. A replay built from the row's values is a new checkout, not a retry. It gets no token for the stored order, and the cap per number limits the payment requests it can send ([ADR-0006](ADR-0006-cap-payment-requests-per-number.md)).
Tokens are random UUIDs with 122 random bits, and the app makes each checkout key the same way, so one SHA-256 without a salt is enough. Salts and slow hashes defend passwords people choose.
Tokens derived by HMAC from a server secret were not chosen. A retry could derive the first token again, but the server would need a secret kept apart from the database, and a way to rotate it without breaking every open order.

Memory only was rejected because a restart loses orders customers have paid for. Firebase and Firestore were rejected at the owner's request. They would also tie the server to Google's SDK and security rules for data that only this server reads.

### Consequences

* Good, because orders, tokens, checkout keys and expiries survive a restart. A retry after a restart returns the order it placed before, and the cap per number still counts the requests sent before the restart.
* Good, because the ordering rules did not change, and the app's tests still run them with no database.
* Good, because a copy of the database does not let anyone read, track or cancel an order through the API, or replay a checkout to get a token for one.
* Good, because a write whose reply is lost doesn't leave memory behind for long. The next write to that order or checkout reads the store and carries on from it. Nothing is lost or written twice.
* Bad, because until that next write, reads show the order as it was before the lost write. A checkout the backend learns about only on its retry isn't handed to the demo kitchen, so in the demo it waits for payment until it expires, or until a restart hands it over.
* Bad, because each change waits for a database round trip while holding the one lock, so changes to all orders happen one at a time. A Neon database waking from suspension delays the first one by a few hundred milliseconds. A database that stops answering holds the lock for up to 30 seconds per call.
* Bad, because only one server instance may run, and a deploy must stop the old one first. The lock and the live per-order flows are in-process, and each instance loads the orders once at startup. Several instances would need to read and lock the row for each change (`SELECT ... FOR UPDATE`) instead of trusting memory, and `LISTEN`/`NOTIFY` to tell each other's trackers about changes.
* Bad, because the server loads every order ever placed at startup and keeps it in memory, so memory and startup time grow with the order history. Loading only recent and unfinished orders, and reading older ones on demand, would fix that.
* Bad, because the fingerprint of each checkout is stored. Changing how it is computed needs a data migration. Without one, a retry after a lost reply that spans the deploy gets 409, the app starts a fresh checkout, and the order is placed a second time.
* Bad, because a checkout retried many times keeps a token hash for each retry.
* Neutral, because the table is created at startup with `CREATE TABLE IF NOT EXISTS`. A migration tool such as Flyway comes in when the schema first changes.

## Confirmation

`PostgresOrderStoreTest` runs against a real Postgres 18, started inside the test JVM by `io.zonky.test:embedded-postgres`, with no Docker. It covers insert, load, lookup by id and by key hash, and update, a status change from a stale copy being refused, and a second order with the same checkout key being refused. With a backend restarted on the same database, it covers an order and its status coming back, a retry returning that order with a new token that works, tokens issued before the restart still working, the cap per number counting orders from before the restart, and a restored payment request expiring with the expiry stored.
It reads every column of every row and finds each token's and checkout key's hash, and no token or key. It replays a checkout built from a row's items, payer and address, with the key hash, the fingerprint or the order id as its key, and none of the answers is the stored order or opens it.
It holds a row lock from another connection, and a status change waiting on it fails after the 30-second socket timeout. It cancels a status change while the statement waits on that lock, and the change still reaches memory once the statement ends. A row whose `body` can't be decoded stops the load with an error that names the order and quotes none of the row.
`ServerTest` places an order over HTTP, builds a new server on the same database, and reads the order with its token. It also restores an unfinished order from Postgres, and the demo kitchen takes it to delivery. With a store call that never returns, `/health` answers 503, and 200 again once the call returns.
`InMemoryFoodBackendTest.aChangeTheStoreCannotSaveIsNotMadeAndARetryMakesItOnce` checks that a failed write changes nothing that a caller or tracker can see, and that a retry then makes the change once. `retryWithTheSameKeyReturnsTheFirstOrder` checks that the retry's token and the first token both work.
Four tests use a store that saves a write and then fails, as a lost reply does. `InMemoryFoodBackendTest.anOrderSavedWhoseReplyWasLostIsPlacedByThatCall` checks that the call still places the order once. `InMemoryFoodBackendTest.aCheckoutSavedWhoseReplyWasLostIsKnownToTheNextCall` checks that a retry gets the order with a working token, a changed cart gets `KEY_REUSED`, and no second order is stored. `InMemoryFoodBackendTest.aMoveSavedWhoseReplyWasLostIsTakenFromTheStore` checks that a cancel after a lost payment is too late, trackers see the stored state, a retried move finds itself made, and later moves work. `InMemoryFoodBackendTest.anOrderTheStoreCannotExpireDoesNotStopTheOthers` checks that the sweep expires the other orders. `InMemoryFoodBackendTest.aDeliveryAddressWithAControlCharacterIsRefusedAsAddress` checks the `ADDRESS` refusal for a zero byte.
`DatabaseSettingsTest` covers a Neon string with `channel_binding`, a port, a percent-encoded user and password, a `jdbc:postgresql://` URL, errors that don't repeat the password, and a `toString` that hides `password` and `sslpassword`. `KitchenTest` checks that a paid order handed to the kitchen reaches delivery, and that a step the store fails once is tried again.
Mutation runs confirmed that these tests fail when memory changes before the store write, when a retry's token is not kept or replaces the earlier ones, when an update ignores the version, when a token is stored as issued, and when the parser drops the `channel_binding` rename or decodes `+` as a space.
Further mutation runs confirmed that they fail when the checkout key is stored as sent, and when `socketTimeout` is unset. The status change then waited 45 seconds, until the test released the lock, and succeeded. They fail when `/health` ignores the lock, and when a store call runs on `Dispatchers.IO` alone or on `Dispatchers.IO + NonCancellable`. Both drop the result of a call whose caller was cancelled, so the store runs it inside `withContext(NonCancellable)` and switches to `Dispatchers.IO` inside that. They also fail when a failed insert or status change doesn't read the store, when a call that finds its own insert answers as a retry, when a cancel maps a stored payment to "cancelled", and when a stored order gets a new flow that its trackers don't watch. They fail when one failed expiry stops the sweep, when the kitchen doesn't retry, when the load error keeps the decoder's message, when a restored order isn't handed to the kitchen, when an address keeps a zero byte, and when `toString` shows the URL's password.
A live run started the installed server twice against a local Postgres 18 with a password user. The order placed before the restart loaded, read with its first token, and reached delivery. A retry returned the same order with a new token, and both tokens worked. With `channel_binding=require` over a connection without TLS, the server refused to start, which shows pgJDBC received the setting. With no traffic, the pool's last connection closed within two minutes of the last query while the server ran.
No test ran against Neon itself.
