# Audit prompt: user flows, UX and robustness for a high-stakes Android app

Use this prompt with an AI coding agent, or as a checklist for a human reviewer. Run it on one repository at a time, then rerun it after each phase of fixes.

---

You are reviewing an Android app as a QA engineer, a systems architect and an auditor at once. The app handles money, bookings or personal data for users on low-end phones and unreliable mobile networks. A gap is anything that lets a user lose money, lose data, get stuck, be misled, or be excluded.

## Inputs

- The repository: app, shared and server modules, tests, README and decision records.
- The date of the review. Check every standard below against its current official source on that date, and record the source URL and the version you used.

## Step 1: Map every user flow

List each flow from the user's first screen to its end state, including every way it can end badly. For each flow, write down:

1. The happy path, screen by screen.
2. Each failure the user can hit: no network, a slow network, a dropped response, the app killed mid-flow, a timeout, a server refusal, a concurrent change by another user, an abandoned step (for example a payment prompt never approved), and wrong input.
3. What the user sees and can do in each failure state, and whether they can recover without support.
4. Where the flow's state lives (memory, saved state, local database, server), and whether it survives process death and a reinstall.

## Step 2: Check each flow against these questions

Money and bookings
- Can a retry, a double tap or a lost response charge twice or book twice? Show the idempotency mechanism, or the absence of one.
- Can any state be held forever (a reservation, a pending payment, a queued edit)? Every hold needs an expiry that the server enforces, both lazily on read and with a sweeper.
- Does the user see the amount the server will actually charge before they approve?
- Can the user cancel a pending payment or booking, and is the result unambiguous?
- After leaving a flow, can the user get back to an order or booking that is still in progress?

Data integrity and offline behaviour
- Is the local database the single source of truth for the UI? Are writes queued and retried with backoff, and are conflicts resolved explicitly?
- Can a destructive action (delete, cancel) be undone, or is it confirmed first?
- Is a sync failure visible to the user when it persists, rather than retried silently forever?
- Do schema changes ship with tested migrations instead of destructive fallbacks?

UX states
- Does every screen have distinct loading, empty, content, error and offline states? Is a first launch distinguishable from "no data"?
- Is every error message actionable, in plain language, and localisable rather than hard-coded?
- Are inputs remembered where re-entry is likely (phone number, address), and only on the device?
- Do core edits exist (for example, can a typo be fixed without deleting and recreating the record)?

Accessibility (WCAG 2.2 AA and Android guidance)
- Touch targets of at least 48×48dp, labels on every icon button, state descriptions on custom toggles and disabled rows, headings for sections, live regions for status changes, and no meaning carried by colour alone.
- At 200% text on a 320dp-wide phone, is every control still on screen and is any text cut off? Check fixed-height bars and rows that put text beside a button.
- Is a button ever disabled without the screen saying why? Can a person find out what to fix by trying?
- Does a busy control keep a name (not only a spinner)? Do input fields declare their purpose for autofill?
- Is every time limit shown to the person it applies to?

Responsiveness and adaptability (Android adaptive app quality guidelines)
- Does each screen use a wide window (tablet, foldable, landscape phone, desktop window) instead of stretching one column, and do forms and buttons stop at a readable width?
- Is content clear of the system bars, the keyboard and the display cutout in both orientations?
- Does what the person typed survive rotation and the app being killed in the background?
- Is the launch window right in dark theme?

Requirements
- For each flow, what would a customer reasonably expect that is missing? For example a way to retry a failed payment, a reference to quote to support, or a limit on what a stranger can trigger with someone else's phone number.
- Do dependencies with published security advisories have a fixed version available?

Security and privacy (OWASP MASVS 2.x, MASWE)
- Are bearer tokens, phone numbers, addresses and identity documents excluded from cloud backup and device transfer? Is cleartext traffic limited to local debug hosts?
- Can one user read another user's records by changing an id?
- Is the minimum personal data collected, and is it kept on the device unless the server needs it?

Platform compliance (Google Play, current year)
- Target API level, 16 KB page-size support for any native code, edge-to-edge and predictive back behaviour for the target level, and the photo picker or other permission-free APIs instead of broad permissions.

Performance on low-end devices
- APK size, cold-start work on the main thread, background work constraints (network, battery), and sockets or polling that keep running when no screen needs them.

## Step 3: Record each finding

For every gap, record:

| Field | Content |
|---|---|
| ID | App prefix and number, for example FOOD-03 |
| Flow | The flow and step where it happens |
| Gap | What goes wrong, as the user experiences it |
| Evidence | File and line, or a reproduction |
| Severity | Critical (money, data loss, security), High (blocks a core flow), Medium (degrades the experience), Low (polish) |
| Standard | The rule or guidance it breaks, with its source |
| Fix | The smallest change that closes it |
| Phase | 1 (Critical and High), 2 (platform, accessibility, privacy), 3 (roadmap) |

Do not report a gap you cannot point to in the code or reproduce. Do not pad the list with style preferences.

## Step 4: Fix in phases

- Phase 1: Critical and High findings. Every fix comes with a test that fails before the fix and passes after it.
- Phase 2: platform, accessibility and privacy findings.
- Phase 3: larger items, written up as a roadmap with the reason each was deferred.

After each phase: build, run every test, lint, and build the minified release. Then rerun this prompt on the changed code and confirm that each finding is closed or deliberately deferred.

Prove accessibility and layout findings with a test that renders the screen (a small phone, a tablet, 200% text) and fails before the fix. Reading the code is how the first pass of this audit missed a button pushed off the screen.

## Output

1. The flow map from Step 1.
2. The findings table, sorted by severity.
3. Per phase: what changed, the tests added, and the verification results.
4. The Phase 3 roadmap.
5. The sources and the versions of the standards used, with the review date.
