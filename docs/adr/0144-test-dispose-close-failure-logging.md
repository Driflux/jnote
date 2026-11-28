# 0144. Test that dispose logs a database close failure

- Status: Proposed
- Date: 2026-11-29
- Issue: #144
- PR: #157

## Context
ADR 0057 (PR #85) made `DatabaseService.dispose()` close the old database on a pooled thread through `closeAndLog`, which logs a failed or timed-out close as a warning instead of losing it. The tests for a timed-out and a failing close called `closeAndLog` directly. If `dispose()` went back to calling `old.close()` on the pooled thread, the exception would be lost again and every test would still pass. Forcing a close failure through `dispose()` needs a seam: the real close timeout is 10 s, and the service creates its `Database` itself.

## Decision
- `DatabaseService` gets `internal var closeTimeoutMillis`, defaulting to `Database.CLOSE_TIMEOUT_MS` (now `internal`). It is passed to each `Database` the service creates. Production never sets it.
- The new test sets it to 100 ms, keeps the database busy with a gated job, calls `dispose()`, and captures the warning through the test framework's `LoggedErrorProcessor.processWarn`. It asserts one `"Closing the JNote database failed"` warning carrying a `TimeoutException`. The test therefore checks the real logger call, not an injected function.

## Alternatives considered
- Inject the warn function into `DatabaseService` as well: the test would check the seam instead of the log, and `LoggedErrorProcessor` already observes warnings in tests.
- Inject a `Database` factory: a wider seam than the one value the test needs.
- Wait for the real 10 s timeout: too slow for the suite.
- Make the close fail through a broken connection: `sqlite-jdbc` gives no reliable way to make `Connection.close()` throw.

## Consequences
- Pros
  - A regression that drops the warning from the dispose path fails a test.
- Cons and what we accept
  - One more mutable `internal` field on the service, set only by tests, like the existing `defaultPath`.
  - The test depends on `LoggedErrorProcessor`, a test framework class.
  - The test keeps the warning collector installed until the gate is released, `dispose()` ran again and a 300 ms settle passed, so a second duplicate warning from the dispose path would make `warnings.single()` fail. The settle is time based because the pooled dispose task exposes no completion handle.
- Follow-up work
  - None.
