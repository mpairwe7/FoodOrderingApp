---
status: accepted
date: 2026-12-10
---

# ADR-0008: Screen tests run on the JVM with Robolectric

## Context and Problem Statement

The first audit could only check accessibility and layout by reading the code, and it missed a button pushed off the screen at large text.
The project had no UI tests. Instrumented tests need an emulator, which CI does not start and many contributors do not have.

## Considered Options

* Instrumented Compose tests on an emulator
* Screenshot tests
* Compose UI tests on the JVM with Robolectric

## Decision Outcome

Chosen option: "Compose UI tests on the JVM with Robolectric".
`ScreensTest` renders the three screens with real fonts (`GraphicsMode.NATIVE`) on a 320dp phone at normal and 200% text, and the menu and checkout on a 1000dp tablet.
It asserts what a person gets: the control is on screen, its text is not cut off, it is at least 48dp, and it tells a screen reader its name and state.
The tests run inside `:app:testDebugUnitTest`, which CI already runs.

Screenshot tests were rejected for now because a changed pixel does not say whether a person can still reach the button.

### Consequences

* Good, because most accessibility and layout fixes have a test that failed before the fix. The audit table marks the ones that were only read: insets, the dark launch window, and whether a live region is actually spoken.
* Good, because the tests need no emulator and take about 20 seconds.
* Bad, because Robolectric's Android 16 image needs Java 21 and this project builds on Java 17, so the screens render on the Android 15 image.
* Bad, because this is not a device. Display cutouts, the keyboard, TalkBack's own behaviour and the Accessibility Test Framework checks (`enableAccessibilityChecks()` does not work under Robolectric) still need an emulator. That is on the roadmap as FOOD-39.

## Confirmation

Ten of the first eleven tests failed against the code before the fixes, each for the gap it names.
`ScreensTest` also checks its own helper: text that is cut off must fail `assertFullyVisible`.
