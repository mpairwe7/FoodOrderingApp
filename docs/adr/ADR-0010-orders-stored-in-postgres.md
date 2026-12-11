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

`InMemoryFoodBackend` keeps the ordering rules and the in-memory state it serves from. It writes every change to an `OrderStore` first, under the same lock. That covers a new order with its checkout key, a status move, a lazy payment expiry, and a token issued by a retry. If the write fails, nothing changes in memory and the error reaches the caller. The HTTP call fails, and the app retries with the same idempotency key. At startup the server loads every stored order before it serves.

The default store keeps nothing, so the app's tests and the demo without a database are unchanged. When `DATABASE_URL` is set, the server uses `PostgresOrderStore`:

* One table, `orders`, created at startup if it is missing. `body` holds the order as JSON and is what the server loads. `payer`, `status`, `version`, `updated_at` and `pay_by` repeat fields for queries. `idempotency_key` is unique, so a checkout key can never belong to two orders.
* A status change is `UPDATE ... WHERE id = ? AND version = ?` with the version it replaces, and fails if no row changed.
* JDBC runs on `Dispatchers.IO` through a HikariCP pool of at most 4 connections. Idle connections close after 60 seconds, so a Neon database with no traffic can suspend. Neon suspends after 5 idle minutes and drops idle connections, and the first query after that waits a few hundred milliseconds for the database to wake. Hikari tests a connection that sat idle before lending it, and the connection timeout is 15 seconds.
* `DATABASE_URL` takes the string Neon gives, `postgresql://user:password@host/db?sslmode=require&channel_binding=require`. pgJDBC doesn't read that form, so the server turns it into a `jdbc:postgresql://` URL and passes the user and password apart. It renames `channel_binding` to pgJDBC's `channelBinding`, because pgJDBC ignores the libpq name and would connect without channel binding. A `jdbc:postgresql://` URL is used as it is. No log line or error message contains the URL.

Which Neon connection string to use is a judgment, not a measurement, and it departs from Neon's default. Neon's guides say to use the pooled string by default, and the direct one for work that needs a single continuous session ([choosing a connection](https://neon.com/docs/connect/choose-connection), [connection pooling](https://neon.com/docs/connect/connection-pooling)). We recommend the direct string for this server. It is one long-running process that keeps its own pool of at most four connections, so PgBouncer would add a hop and save no connections. The pooled string, with `-pooler` in the host, also works. The store runs single statements, and Neon's PgBouncer runs in transaction mode and supports the protocol-level prepared statements pgJDBC uses. Use it when several processes share the database.

After a restart, the demo kitchen carries each unfinished order on from its stored status, so it still reaches delivery. A payment request still waiting is answered again by the demo rules for its number, unless its window has passed, in which case the order expires as before ([ADR-0005](ADR-0005-payment-request-expiry.md)). A real MTN or Airtel callback is sent once, so one that arrives while the server is down is lost. The reconciliation on the roadmap (FOOD-11) covers that.

Access tokens are kept only as SHA-256 hashes, in memory and in the database. A security review of this change prompted that. Stored as issued, a token in a backup or behind a read-only database role would let the reader act as the customer through the API, by tracking the order or cancelling a payment request still waiting. Reading the data should not grant that.
A hash can't be given back, so a retry of an accepted checkout no longer returns the first token. It issues a new one, stores its hash with the order before the reply, and returns it. Every token issued for the order keeps working. The customer who lost the first reply gets a working token. Replaying a checkout still needs its random idempotency key and the same items, payer and address, as before ([ADR-0004](ADR-0004-per-order-access-tokens.md)).
Tokens are random UUIDs with 122 random bits, so one SHA-256 without a salt is enough. Salts and slow hashes defend passwords people choose.
Tokens derived by HMAC from a server secret were not chosen. A retry could derive the first token again, but the server would need a secret kept apart from the database, and a way to rotate it without breaking every open order.

Memory only was rejected because a restart loses orders customers have paid for. Firebase and Firestore were rejected at the owner's request. They would also tie the server to Google's SDK and security rules for data that only this server reads.

### Consequences

* Good, because orders, tokens, checkout keys and expiries survive a restart. A retry after a restart returns the order it placed before, and the cap per number still counts the requests sent before the restart.
* Good, because the ordering rules did not change, and the app's tests still run them with no database.
* Good, because a copy of the database does not let anyone read, track or cancel an order through the API.
* Bad, because each change waits for a database round trip while holding the one lock, so changes to all orders happen one at a time. A Neon database waking from suspension delays the first one by a few hundred milliseconds.
* Bad, because only one server instance may run. The lock and the live per-order flows are in-process, and each instance loads the orders once at startup. Several instances would need to read and lock the row for each change (`SELECT ... FOR UPDATE`) instead of trusting memory, and `LISTEN`/`NOTIFY` to tell each other's trackers about changes.
* Bad, because the server loads every order ever placed at startup and keeps it in memory, so memory and startup time grow with the order history. Loading only recent and unfinished orders, and reading older ones on demand, would fix that.
* Bad, because a write the database commits but whose reply is lost leaves memory one step behind. Later writes to that order or checkout key fail until the server restarts and loads the stored state. Nothing is lost or written twice.
* Bad, because a checkout retried many times keeps a token hash for each retry.
* Neutral, because the table is created at startup with `CREATE TABLE IF NOT EXISTS`. A migration tool such as Flyway comes in when the schema first changes.

## Confirmation

`PostgresOrderStoreTest` runs against a real Postgres 18, started inside the test JVM by `io.zonky.test:embedded-postgres`, with no Docker. It covers insert, load and update, a status change from a stale copy being refused, and a second order with the same checkout key being refused. With a backend restarted on the same database, it covers an order and its status coming back, a retry returning that order with a new token that works, tokens issued before the restart still working, the cap per number counting orders from before the restart, and a restored payment request expiring with the expiry stored. It also reads every column of the row and finds each token's hash and neither token.
`ServerTest` places an order over HTTP, builds a new server on the same database, and reads the order with its token.
`InMemoryFoodBackendTest.aChangeTheStoreCannotSaveIsNotMadeAndARetryMakesItOnce` checks that a failed write changes nothing that a caller or tracker can see, and that a retry then makes the change once. `retryWithTheSameKeyReturnsTheFirstOrder` checks that the retry's token and the first token both work.
`DatabaseSettingsTest` covers a Neon string with `channel_binding`, a port, a percent-encoded user and password, a `jdbc:postgresql://` URL, and errors that don't repeat the password. `KitchenTest` checks that a paid order handed to the kitchen reaches delivery.
Mutation runs confirmed that these tests fail when memory changes before the store write, when a retry's token is not kept or replaces the earlier ones, when an update ignores the version, when a token is stored as issued, and when the parser drops the `channel_binding` rename or decodes `+` as a space.
A live run started the installed server twice against a local Postgres 18 with a password user. The order placed before the restart loaded, read with its first token, and reached delivery. A retry returned the same order with a new token, and both tokens worked. With `channel_binding=require` over a connection without TLS, the server refused to start, which shows pgJDBC received the setting. With no traffic, the pool's last connection closed within two minutes of the last query while the server ran.
No test ran against Neon itself.
