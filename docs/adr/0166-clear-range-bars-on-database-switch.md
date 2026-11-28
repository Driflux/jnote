# 0166. Clear the range bars when a database switch clears the gutter cache

- Status: Accepted
- Date: 2026-11-29
- Issue: #166
- PR: #168

## Context
Switching the database in the settings neither publishes `NotesChanged` nor restarts the daemon. The next marker pass calls `GutterNoteService.notesFor`, whose `discardIfDatabaseChanged` sees the new database and clears the file cache and the position tracking. That pass gets `null` (the new entry is still loading) and returns early: it drops the note icons but leaves the range bars, because `RangeBars` keeps what the last update asked for. When the load finishes with an empty list, `FileNoteCache.finish` compares it with the empty list of the fresh entry, sees no change, and does not restart the daemon. So in a database that has no notes for the open file, the old database's bars stay until some unrelated pass (an edit, for example) runs the empty branch of `NoteLineMarkerProvider`.

The issue offered two fixes: report the first result after a switch-clear as a change, or clear the range bars when `discardIfDatabaseChanged` clears the cache.

## Decision
`discardIfDatabaseChanged` calls a new `RangeBars.forgetAll()` in the same block that clears the cache and the positions. `forgetAll()` drops every requested bar list at once and removes the applied highlighters on the EDT through the private `clear()`, the same removal `dispose()` and the icon-option-off path (#118) use.

After the clear, a new database with notes for the file still redraws: the load result differs from the fresh entry's empty list, `finish` reports a change, and the restarted pass requests the new bars. A database with no notes needs nothing more, because the bars are already gone.

Non-empty bar requests that an older pass queued before the clear are dropped: `apply` on the EDT checks that the request still matches `requested`, which `forgetAll()` emptied. Only a later `update` with the same list can make such a request match again (see Consequences).

`discardIfDatabaseChanged` reads the current database inside its lock (PR #163, already on main). Read outside it, a pass that read database A and was delayed before the lock could, after another pass had recorded B, record A again and clear the cache, the positions and every file's bars, with no pass guaranteed to redraw them.

## Alternatives considered
- Report the first result after a switch-clear as a change (restart the daemon even when the result is empty). Treating `null` as different from an empty list in `finish` would also restart the daemon on the first load of every newly opened file that has no notes, an extra highlighting pass per file open that the lightweight principle rules out (`testAFileWithoutNotesDoesNotRestartTheDaemon` encodes it). Restricting it to entries created by a switch-clear needs a flag on the cache entry and on `clear()`, which is more state than one call, and it overlaps the `Entry`/`finish` code that PR #163 rewrote (`replacing`, `LoadedNotes`).
- Clear the bars in the `null` branch of `NoteLineMarkerProvider`. `null` also means "first load of this file" and "cache overflowed and was cleared", where the bars shown are still right; clearing there would make them flicker off until the load finishes, and the branch would need to know about database switches to avoid it.

## Consequences
- Pros: one call at the place that already knows the database changed; no extra daemon pass; bars of the old database disappear once the EDT runs the removal that the first pass after the switch queues.
- Cons: on a switch to a database that does have notes for the file, the bars disappear for the time of one load and come back with the restarted pass. Icons already behave that way.
- An old pass that read the old database's notes before the switch and only reaches `rangeBars.update` after the clear can still draw the old bars again: `apply` compares bar lists and the document stamp, not database generations, and with an empty new result nothing restarts the daemon to remove them. PR #163 narrows it: its `track` returns `null` when the switch happened before `track` runs, so such a pass stops before the update. A switch that lands between `track` and `rangeBars.update` stays open. So does a late old pass whose result was empty: the empty branch of `NoteLineMarkerProvider` skips `track`, so its `update(emptyList())` can remove the new database's bars. Closing it means checking the snapshot's database and registering the bar request under the same service lock that `discardIfDatabaseChanged` holds when it calls `forgetAll()`, which is left for a follow-up.
- The reason for the call: with an empty first result for the new database the daemon is not restarted, so no later pass would remove the old bars.
