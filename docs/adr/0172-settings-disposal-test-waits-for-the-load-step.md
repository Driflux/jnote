# 0172. The settings disposal test waits for the load step to finish

- Status: Accepted
- Date: 2026-11-29
- Issue: #172
- PR: #173

## Context
ADR 0108 made the settings page (`JNoteConfigurable`) load `DbPathSettings` on the application pool and then run one step on the EDT. That step fills the field only if its panel generation is still current. `testDisposingBeforeTheSettingArrivesDropsTheLoad` checks that a panel disposed before the load completes is not filled.

The test released the load, waited for the loader to return, and then dispatched EDT events for 20 x 10 ms. The loader returns before the future chain queues the EDT step. If the worker was late by more than that window, the step had not run when the test asserted, so the test passed even with the generation check removed. With the check removed and a 500 ms delay added after the loader, the old test passed.

## Decision
- `createPanel` keeps the future of the EDT step in `loadStep`, an `internal` property with a private setter. The future completes normally after the step runs, both when it fills the field and when it returns early for a stale generation. If the loader throws, the future completes exceptionally and the step does not run.
- The disposal test dispatches EDT events until `loadStep` is done, then calls `join()` so that a failed load fails the test (the test loader also fails if its latch times out), and only then asserts that the field is still disabled and empty. The test no longer waits for a fixed time.
- Production behavior does not change. The property only keeps a reference to the future that was already created.

## Alternatives considered
- A callback seam (`onLoadStepDone: () -> Unit`) called from a `finally` block in the EDT step: it adds a call to production code, and it does not report a loader failure, because the step never runs then. The future already exists and reports both. Rejected.
- Post a marker with `invokeLater` from the test after the loader returns and wait for it: the worker can queue the EDT step after the marker, so the order is not certain. Rejected.
- A longer polling window: the test is still timing-based and only fails less often. Rejected.

## Consequences
- Pros: the test fails whenever the stale step changes the field, because it asserts only after the step has run. With the generation check removed and the same 500 ms delay, the new test fails at `assertFalse(field.isEnabled)`.
- Cons and what we accept: one more `internal` member on `JNoteConfigurable` used only by tests, next to the existing `loadSettings` seam.
- Follow-up work: none.
