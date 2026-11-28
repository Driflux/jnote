# 0132. Bind gutter preview actions to the notes snapshot

- Status: Proposed
- Date: 2026-11-29
- Issue: #132, #143
- PR: TBD

## Context
ADR 0023 (Hover preview) binds the card actions to the database the cached notes came from, because note ids repeat across databases. The popup read that database in a separate call. `GutterPreviewController` asked `PreviewSource.notesAt` for the cards, and `NotePreviewPopup` then asked `PreviewSource.database()` for the actions. `GutterNoteService` answered both from `seenDatabase` in two separate `synchronized` blocks. A marker pass on a pooled thread replaces `seenDatabase` and clears the cache in `discardIfDatabaseChanged`. If that ran between the two calls, cards read from database A got actions bound to database B. The uid check in the actions does not catch this when B is a copy of A with the same ids and uids. ADR 0023 lists this as a known limit. Issues #132 and #143 report the same race from two review passes, so one change closes both.

`seenDatabase` is also not a reliable record of where the cached notes came from. The marker pass records `DatabaseService.current()` in `notesFor`, and the asynchronous `load` reads `DatabaseService.database` on its own later. Two cases follow (Codex review of this PR):
- The first pass records `Current(A, null)` while A is not open yet. If the user switches A to B and back to A before the next pass, the load can fill the cache with B's notes, and the next pass keeps the entry because a `null` database counts as the same. The preview then pairs B's cards with A's actions.
- Right after the first load, `seenDatabase.database` is still `null` until the next pass. The first version of this change returned no preview in that window, and the controller does not ask again while the pointer stays on the same line.

The races were traced from the code. The second case is reproduced by a test (below). The first needs two database switches inside one marker pass interval and was not reproduced.

## Decision
- `FileNoteCache` stores a `LoadedNotes(database, notes)` per file. `GutterNoteService.load` returns the `Database` it queried together with the notes it read from it, and `null` when the database file does not exist and nothing was read. `lookup` still returns only the notes, so the marker pass is unchanged. `peek` returns the whole `LoadedNotes`. A reload with equal notes from another database replaces the stored database without reporting a change, so the entry always names the database of its latest load.
- A new type `PreviewNotes(database, notes)` carries the notes covering a line together with that database. `PreviewSource.notesAt` returns `PreviewNotes?`, and `null` means there is nothing to preview. `PreviewSource.database()` is removed, so the popup has no second place to ask for a database.
- `GutterNoteService.notesCovering` peeks the entry once and uses its database only when it is the same instance as `DatabaseService.current().database`. A switched database, a database not yet reopened after a switch, or an entry with no database gives `null`. It syncs the RangeMarker lines with that same database and returns the covering notes with it. `seenDatabase` is no longer read on this path.
- `GutterPreviewController` passes the snapshot it read when the show delay ends straight to `PreviewPresenter.show`. `NotePreviewPopup` builds the actions from `preview.database` and the cards from `preview.notes`.
- A database switch after the snapshot was read still leaves the actions bound to the old database. That is the behavior ADR 0023 already defines. The old database is closed, and the action fails with a notification instead of touching a note in the new database. If such a late snapshot syncs positions after `positions.clear`, the tracked document holds the old database. The next marker pass replaces it, because `NotePositions.sync` starts over when the database instance differs, and a write back to the closed old database ends in `DatabaseClosedException`, which is ignored.

## Alternatives considered
- **Keep `database()` and read it under the same lock as `notesAt`.** The two calls are still separate calls from different classes, and nothing stops a later caller from pairing them across a switch. Rejected for one return value that carries both.
- **Read `seenDatabase` and `cache.peek` in one `synchronized` block (the first version of this change).** It closes the race between the two calls, but `seenDatabase` is what the pass saw, not what the load read. It misses both cases in the Context. Rejected for the database recorded by the load.
- **Put the database into each `CachedNote`.** Every note in one cache entry comes from the same database, so a per-note field repeats one value and adds a reference to every cached note. Rejected for one field on the entry.
- **Make `FileNoteCache` generic over its value.** Its "first empty load is not a change" rule needs to know what an empty value is, and its only user is `GutterNoteService`. Rejected for the concrete `LoadedNotes`.
- **Make `GutterPreviewController` generic over the snapshot type** so its tests need no `Database`. The controller only checks for `null` and passes the value on, and a `Database` built from a path opens nothing until its first query. Rejected as a type parameter with no user.
- **Also move the marker pass (`notesFor` and `track`) to the database recorded by the load.** `track` still reads `seenDatabase`, so after the A to B to A sequence in the Context the icons can show B's notes and a save can write their anchors into A by id. That is the same root cause, but it is the icon and write back path, not the preview this issue covers, and fixing it also needs `discardIfDatabaseChanged` to stop treating a `null` database as the same. Split into its own issue (see the PR).
- **Link this ADR from ADR 0023.** CONTRIBUTE.md says ADRs are not edited, only added. Rejected. This ADR names 0023.

## Consequences
- Pros
  - Cards and their actions always come from one read of one cache entry, and that entry names the database its notes were read from. The state "cards from A, actions on B" has no representation on the preview path.
  - The preview works right after the first load, before the next marker pass.
  - The lookup takes no service lock and still does no I/O on the EDT. Measured with `JNOTE_PERF=1` (`GutterHoverCostTest`, 5,000 lines, 20 notes): see the PR for the numbers against main.
- Cons and what we accept
  - Each cache entry holds one more reference.
  - The marker pass keeps its `seenDatabase` logic. Its gap is tracked separately.
- Follow-up work
  - The marker pass gap above, as its own issue.
