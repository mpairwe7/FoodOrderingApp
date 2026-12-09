---
status: accepted
date: 2026-12-10
---

# ADR-0002: Clean Architecture with use cases only where there is logic

## Context and Problem Statement

The app has three screens over a menu, a cart and orders.
The checkout has real rules (validation, retries, key handling); reading the menu or the cart has none.
How strictly should the layers be separated?

## Considered Options

* ViewModels call Room and Ktor directly
* A use case class for every action, including one-line reads
* Domain interfaces for every repository, and a use case only where there is logic to own

## Decision Outcome

Chosen option: "Domain interfaces for every repository, and a use case only where there is logic to own".
`domain` holds `MenuRepository`, `CartRepository`, `OrderRepository` and `PlaceOrderUseCase`.
`data` implements them with Room and the shared Ktor clients.
ViewModels depend on domain types only, and dependencies are wired by hand in `AppContainer`.

### Consequences

* Good, because the checkout rules are tested without Android or a network.
* Good, because there are no pass-through classes that a reader has to step through.
* Bad, because adding a use case later means touching the ViewModel that currently calls the repository.

## Confirmation

`PlaceOrderUseCaseTest` and `CartViewModelTest` run as plain JVM tests with an in-memory DAO and backend.
