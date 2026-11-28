# 0131. Serialize switching to an existing DB with export moves

- Status: Proposed
- Date: 2026-11-29
- Issue: #131
- PR: #TBD

## Context
Export (ADR 0016, PR #81) checks that the target file is not the active database and moves the finished file onto the target in one job on the DB executor. A DB path change is meant to serialize with that job. `CopyThenSwitch` does: `DatabaseCopier.copy` runs the copy and `DatabaseService.replace` in one job on the old database's executor. `SwitchToExisting` did not. It called `requireUsable` and then `service.replace` on the caller thread, under the service lock only.

So a switch onto the export target could land between the export's check and its move. The export then overwrote the file that had just become the active database.

## Decision
- `DbPathSwitcher` runs the `SwitchToExisting` step as one job on `current.database` when a database object exists: `requireUsable(target)`, `checkCancelled()`, then `service.replace(current, target)`. The existing `swap` loop still retries when `replace` returns false, so a retry runs the check again on the new current database.
- The job goes through a new `Database.runInOrder`, which queues a block on the database's executor without opening its connection. `submit` is now `runInOrder` plus the connection. So a switch away from a database file that cannot be opened still works, as it did before. That switch is how a user recovers from a broken database file.
- With no database object (nothing opened in this session), the step runs on the caller thread as before. No export job can be in flight without that object.
- The target check moves into the job together with `replace`, beyond the issue's suggestion. Moving only `replace` leaves this order: the switch checks the target, the export's move job overwrites it with JSON, then `replace` runs and makes the JSON file the active database. With the check inside the job, the switch sees the JSON file and is refused with the existing `UnusableTarget` notification.

## Alternatives considered
- Move only `replace` into the job (the issue's suggestion): closes the reported window but lets the switch land on a file the export has just overwritten, as described above.
- Take the service lock in the export job: the export would block every `service.database` caller, including the EDT, while it moves the file.
- Check the active database again after the move and undo it: the old content of the target is already gone.

## Consequences
- Pros
  - An export and a switch to an existing file can no longer interleave between the export's check and its move. Either the export finishes first and the switch re-checks the file, or the switch finishes first and the export refuses the active database.
- Cons and what we accept
  - The target check (header read and the open-and-migrate probe) now holds the old DB thread for its duration, so DB jobs queued behind it wait. This happens only during a DB path change in a background task.
  - The test that forces the bad interleaving waits up to two seconds for the active path to change while the export job runs. With the fix it always waits the full two seconds. Without the fix the path changes after the target check, which took far less than that in the runs I made, so the test catches a regression only when that check is fast enough.
  - The guarantee holds for jobs on the same executor. An export move job that was already running on the old executor when a switch retired it keeps running if the old database's close times out (10 s). If it stalls for longer than that between reading the active path and moving the file, and a second switch lands in that gap, it can still overwrite the new target. Reading the path and moving the file take microseconds, so this is accepted.
  - A concurrent `DatabaseService.switchTo` that closes the old database between `current()` and the job makes the switch fail with `DatabaseClosedException` instead of retrying. `switchTo` has no production caller, and the settings UI runs one path change at a time.
- Follow-up work
  - None.
