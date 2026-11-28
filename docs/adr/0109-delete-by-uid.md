# 0109. Delete identifies notes by uid

- Status: Proposed
- Date: 2026-11-27
- Issue: #109
- PR: linked from issue #109

## Context
The Tool Window's Delete button and Delete key, and the gutter preview's Delete, find the note by its numeric id. Since PR #89 (ADR 0023) the delete also passes the uid and skips the row when the row with that id has another uid, and ADR 0121 keeps that check as a list of `(id, uid)` pairs. Without that check, between a DB path switch and the next list reload, the selected row still holds an id from the old database. If the new database has a note with the same id, that note was deleted instead. SQLite also reuses the highest id after a delete (the `note` table has no `AUTOINCREMENT`), so the same can happen across IDE processes sharing one database. The id is only a lookup key that has to be confirmed by the uid, so every caller carries two values for one identity.

## Decision
- `NoteRepository.deleteReturningTagIds` and `NoteDeletion.delete` take uids. Inside the `BEGIN IMMEDIATE` transaction each uid is looked up, and only the row found by that uid is deleted (by its current id). A uid with no row is skipped.
- `JNotePanel` passes `Note.uid` for the detail's delete button and `NoteSummary.uid` for a multi-row Delete (ADR 0121). `GutterNoteActions.delete` passes its note's uid to the same API; its `(noteId, uid)` signature is unchanged, and it keeps refreshing silently when the note is gone.
- When fewer notes were deleted than requested, the panel shows a WARNING, "Note not found" / "1 selected note was not found in the current database. The list was refreshed." (`toolWindow.error.deleteStale.*`, English and Korean, with the count of notes not found). Whenever the delete returns without a database error, `NotesChanged` is published, so the list reloads, even when nothing was deleted. Before, a delete of a missing note refreshed the list silently.
- Undo is unchanged: `NoteDeletion` keeps the database it deleted from, and restores the deleted rows with their original id and uid.

## Alternatives considered
- **Keep the id lookup with the uid check (main since PR #89).** Same protection against another note with a reused id. It also skips a stale selection after a DB switch when the new database holds the same note under another id, but it still deletes that copy when the ids happen to match, so it does not tie the selection to its database either. A note that only changed id (it cannot today) would be missed, and every caller has to carry both values. The uid is the stable identity used by import and copy already. Rejected.
- **Clear the selection on a DB switch.** Closes one path but not the id reuse across processes. Rejected.
- **Add `AUTOINCREMENT` to stop id reuse.** A schema migration, and it does not help the DB switch. Rejected.

## Consequences
- Pros
  - A stale row can no longer delete another note, whatever the database or process.
- Cons and what we accept
  - The lookup is by the `uid` unique index instead of the primary key, one indexed read per note.
  - In the Tool Window, deleting a note that is already gone now shows a warning instead of a silent refresh. The gutter preview still refreshes silently.
  - A stale selection from before a DB switch deletes the note with the same uid in the new database, for example a copy imported from the old one (import keeps the uid), and the warning does not show because the note was found. That note is the same note by uid, and its Undo notification can restore it into the database it was deleted from while that database is still open. Tying the selection to the database it was read from would close this, and is left out of this PR.
- Tests
  - `NoteDeletionTest`: a stale uid whose id was reused deletes nothing and keeps the new note; a selection from the database before a switch deletes nothing in the new database when that database holds another note under the same id; existing cases use uids. The test PR #89 added for a reused id with another uid is replaced by the stale-uid case, which covers the same situation.
  - `NoteDetailPanelTest.testDeletingAStaleNoteWhoseIdWasReusedReportsItAndKeepsTheOtherNote`: the panel reports the stale delete, keeps the other note, and refreshes.
