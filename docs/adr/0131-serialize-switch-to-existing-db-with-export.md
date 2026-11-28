# 0131. Serialize switching to an existing DB with export moves

- Status: Proposed
- Date: 2026-11-29
- Issue: #131
- PR: #155

## Context
Export (ADR 0016, PR #81) checks that the target file is not the active database and moves the finished file onto the target in one job on the DB executor. A DB path change was meant to serialize with that job. `CopyThenSwitch` does, because `DatabaseCopier.copy` runs the copy and `DatabaseService.replace` in one job on the same executor. `SwitchToExisting` did not. It called `requireUsable` and then `service.replace` on the caller thread, under the service lock only.

So a switch onto the export target could land between the export's check and its move. The export then overwrote the file that had just become the active database.

## Decision
- `DatabaseService` gets a second lock, `pathChange`, and `withActivePath(block)`. The block receives the active path and the path cannot change until the block returns. `replace` and `switchTo` take `pathChange` before the existing `lock`. The `database` getter and `current()` take only `lock`, so they never wait for a block (the EDT never waits on an export or a switch).
- `NoteExporter` takes `withActivePath` instead of an `activeFile` getter. Its move job reads the active path, compares it with the target and moves the file inside one `withActivePath` block. `ExportNotesTask` passes `service.withActivePath`.
- `DbPathSwitcher` runs the whole `SwitchToExisting` step inside `withActivePath`: `requireUsable(target)`, `checkCancelled()`, then `replace`. `checkCancelled()` also runs right after the lock is acquired, before the probe, so a switch cancelled while waiting for an export neither fails on a file the export just overwrote nor migrates the target (review of PR #155). The existing `swap` loop still retries when `replace` returns false.
- `CopyThenSwitch` takes the same lock inside the copy job on the DB thread, only around a cancellation check, the last `requireNothingAt`, the move of the finished copy onto the target, and `replace` (with the cleanup when `replace` fails). When the old file does not exist there is nothing to copy, and the cancellation check, `requireNothingAt` and `replace` run inside the lock the same way. `DatabaseCopier.copy` gets an `exclusive` wrapper parameter for that. Writing the temp copy stays outside the lock. The caller thread never holds the lock while it waits for the copy job, because an export move queued on the same executor would then wait for the lock while the copy job waits behind it.
- The target check is inside the lock together with `replace`. Locking only `replace` leaves this order: the switch checks the target, the export moves JSON onto it, then `replace` makes the JSON file the active database. With the check inside, the switch sees the JSON file and is refused with the existing `UnusableTarget` notification.

- Reasons kept from code comments in the touched files:
  - `DatabaseCopier` writes the copy to a temp file and moves it in one step, so the target never shows a half-written state. The temp file is deleted in a `finally` and is a no-op after the move.
  - `ATOMIC_MOVE` overwrites an existing file, so `requireNothingAt` runs again right before the move, inside the lock. Leftover `-wal` and `-shm` files could be merged into a new file as if they were its content, so all three must be absent.
  - Cancellation is checked after the lock is acquired and before the move. After the move it is no longer honoured: the copy is either kept together with the switch or removed together with it.
  - A database not opened in this session can still have data in `-wal` from an earlier crash, so `checkpointLeftoverWal` connects briefly and checkpoints it.
  - After a successful copy and `replace` the old connection is set to `query_only`, so writes already queued behind the copy fail instead of landing only in the old file.
  - `pathChange` guards path changes and any work that reads the active path and relies on that decision. The lock order is always `pathChange` then `lock`.

## Alternatives considered
- Run the switch step as a job on `current.database`'s executor (the issue's suggestion, and the first version of this PR). It only serializes with exports that run on the same executor. An export job left on a retired executor, kept alive past a close timeout, could still overwrite a later switch's target (review of #131). It also opened the old database just to queue the job, so a switch away from an unopenable file failed.
- Move only `replace` under the lock or onto the executor: lets the switch land on a file the export has just overwritten, as described above.
- Use the existing service `lock` for the export: every `service.database` call, including those on the EDT, would wait for the file move.
- Check the active database again after the move and undo it: the old content of the target is already gone.

## Consequences
- Pros
  - The active path cannot change between an export's check and its move, whichever executor the export runs on, for both kinds of switch. Either the export moves first and the switch then refuses the overwritten file, or the switch lands first and the export refuses the active database.
  - A switch to an existing file does not touch the old database, so it still works when the old file cannot be opened.
- Cons and what we accept
  - The target check (header read and the open-and-migrate probe) holds `pathChange` while it runs. An export reaching its move step waits for it. Both run in background tasks.
  - A copy whose target an export has just written fails with the existing "file already exists" error instead of switching.
- Follow-up work
  - `DatabaseCopier` sets `PRAGMA query_only` on the old connection after `replace` has succeeded. If that statement fails, the switch reports a failure although the active path already changed, and the settings are not saved. This order predates this change and is left for its own issue.
