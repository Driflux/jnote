# 0132. Bind gutter preview actions to the notes snapshot

- Status: Proposed
- Date: 2026-11-29
- Issue: #132, #143
- PR: TBD

## Context
ADR 0023 (Hover preview) binds the card actions to the database the cached notes came from, because note ids repeat across databases. The popup read that database in a separate call. `GutterPreviewController` asked `PreviewSource.notesAt` for the cards, and `NotePreviewPopup` then asked `PreviewSource.database()` for the actions. `GutterNoteService` answered the two calls from `seenDatabase` in two separate `synchronized` blocks. A marker pass on a pooled thread replaces `seenDatabase` and clears the cache in `discardIfDatabaseChanged`. If that ran between the two calls, cards read from database A got actions bound to database B. The uid check in the actions does not catch this when B is a copy of A with the same ids and uids. ADR 0023 lists this as a known limit. Issues #132 and #143 report the same race from two review passes, so one change closes both.

The race was traced from the code, not reproduced. It needs a database switch and a marker pass to land between two calls on the EDT that run back to back.

## Decision
- A new type `PreviewNotes(database, notes)` carries the notes covering a line together with the `Database` whose cache supplied them. `PreviewSource.notesAt` returns `PreviewNotes?`, and `null` means there is nothing to preview. `PreviewSource.database()` is removed, so the popup has no second place to ask for a database.
- `GutterNoteService.notesCovering` reads `seenDatabase` and `cache.peek` in one `synchronized(this)` block. `discardIfDatabaseChanged` replaces `seenDatabase` and clears the cache inside the same lock. The notes read there therefore belong to the database read there. Then the database is checked against `DatabaseService.current()` as before, the RangeMarker lines are synced with that same database, and the covering notes go out with it.
- When the seen database is not open yet (`seen.database == null`), `notesCovering` returns `null`. Before, it returned the notes, and the popup then returned no handle because `database()` was `null`. The user sees no preview in both versions.
- `GutterPreviewController` passes the snapshot it read when the show delay ends straight to `PreviewPresenter.show`. `NotePreviewPopup` builds the actions from `preview.database` and the cards from `preview.notes`.
- A database switch after the snapshot was read still leaves the actions bound to the old database. That is the behavior ADR 0023 already defines. The old database is closed, and the action fails with a notification instead of touching a note in the new database.

## Alternatives considered
- **Keep `database()` and read it under the same lock as `notesAt`.** The two calls are still separate calls from different classes, and nothing stops a later caller from pairing them across a switch. Rejected for one return value that carries both.
- **Check in the popup that `database()` still equals the database the notes came from.** The notes do not record their database, so there is nothing to compare with unless the snapshot exists anyway. Rejected.
- **Put the database into each `CachedNote`.** Every note in one cache entry comes from the same database, so a per-note field repeats one value and adds a reference to every cached note. Rejected for one field on the snapshot.
- **Make `GutterPreviewController` generic over the snapshot type** so its tests need no `Database`. The controller only checks for `null` and passes the value on, and a `Database` built from a path opens nothing until its first query. Rejected as a type parameter with no user.
- **Write a test that fails on the old code first.** The fix changes the `PreviewSource` and `PreviewPresenter` signatures, so a test of the new contract does not compile against the old one. Driving the old code into the race would need a hook between two EDT calls that run back to back. Rejected. The new types leave no second call to race with. Tests pin that the snapshot reaches the popup whole.

## Consequences
- Pros
  - Cards and their actions always come from one read. The state "cards from A, actions on B" has no representation.
  - The lookup takes one service lock instead of two, and still does no I/O on the EDT. Measured with `JNOTE_PERF=1` (`GutterHoverCostTest`, 5,000 lines, 20 notes): the median preview lookup per line change was 2.9 us. See the PR for the comparison with main.
- Cons and what we accept
  - `cache.peek` now runs while the service lock is held. It takes the cache lock inside it. `discardIfDatabaseChanged` already takes the two locks in the same order, and the cache calls its callbacks outside its lock, so the lock order does not change.
- Follow-up work
  - None.
