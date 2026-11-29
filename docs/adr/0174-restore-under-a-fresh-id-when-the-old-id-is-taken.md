# 0174. Restore a deleted note under a fresh id when its old id is taken

- Status: Proposed
- Date: 2026-11-29
- Issue: #174
- PR: #176

## Context
`note.id` is `INTEGER PRIMARY KEY` without `AUTOINCREMENT`, so SQLite gives a new note the highest id plus one. After the newest note is deleted, the next note created gets that note's id. Delete shows an undo notification for 8 seconds (intent.md section 4), and a note created in that window, for example from the gutter "+" or an AI import, can take the id of a deleted note.

`NoteRepository.restoreAll` (ADR 0121) inserted every deleted note under its old id in one transaction. One taken id failed the insert with a primary key conflict and rolled back the whole batch, including the notes whose ids were still free. `restore`, used for one note, delegates to `restoreAll`, and the Tool Window and the gutter preview (ADR 0023) undo one note through the same `NoteDeletion.undo` list API, so a single-note undo failed the same way for its note. The new tests reproduce both on the code before this change with `SQLITE_CONSTRAINT_PRIMARYKEY`.

## Decision
- `restoreAll` inserts a note under its old id when no row has that id. Otherwise it inserts with a null id, so SQLite assigns a fresh one, and attaches the note's tags to the id that was actually inserted. The restored rows are read back by those ids before the commit. The batch stays one transaction.
- The check for a taken id is a `CASE WHEN EXISTS` inside the `INSERT`, not a separate read before it. In WAL mode a deferred transaction that starts with a read and then writes fails with `SQLITE_BUSY_SNAPSHOT` when another connection, such as a second IDE, committed in between, and the busy timeout cannot wait that out. Starting with the `INSERT` takes the write lock first, as the old code did. A throwaway probe with two sqlite-jdbc connections showed both outcomes (Codex review of PR #176).
- The case where the row with the old id is the same note, such as a second undo of the same delete, still fails. The insert with a fresh id then breaks the `uid` unique constraint and the whole undo rolls back as before. So only a row with a different uid leads to a fresh id, and no separate uid compare is needed.
- Single-note undo gets the fix with no further change, because `restore` delegates to `restoreAll`.
- The uid is the note identity everywhere else (ADR 0109, 0167, and the uid upsert of JSON format v1), so a restored note whose id changed is still the same note. After an undo, the Tool Window and the gutter reload on `NotesChanged`.

## Alternatives considered
- **Add `AUTOINCREMENT` so ids are never reused.** SQLite cannot add it with `ALTER TABLE`, so a migration has to rebuild the `note` table for every user, under the migration rules of ADR 0002. ADR 0023 rejected it for the same reason. Rejected.
- **Restore each note on its own and skip the one that conflicts.** The undo would end half applied, or drop a note without saying so. ADR 0121 chose one transaction for this reason. Rejected.
- **Always restore under a fresh id.** It drops the free-id check, but every undo would change the ids of every restored note, which ADR 0121 and the existing tests promise to keep. Rejected.

## Consequences
- Pros
  - Undo brings back every deleted note with its tags, also when a note was created during the undo window.
  - The fix is in one place and covers batch and single-note undo.
- Cons and what we accept
  - A note restored under a fresh id has a different id from before the delete. Code that held the old id sees the note as gone. The Tool Window list and the gutter reload after the undo and read the new row, and selection requests carry the uid (ADR 0167). A gutter preview that was already open keeps the old id, and its Open and Edit look the note up by that id and go on only when the uid matches (ADR 0023), so they do nothing for that note until the preview is reopened.
  - Within one batch, a fresh id given to an earlier note can be the old id of a later note, which then also gets a fresh id. Only the id changes. The list orders by `updated_at` and uses the id only as a tie-breaker.
  - Each restored note costs one extra primary key lookup inside its `INSERT`.
- Tests
  - `NoteRepositoryTest.restoreGivesAFreshIdWhenAnotherNoteTookTheOldId`: a single restore whose id was reused gets a fresh id with its tags, and the note that took the id is untouched (failed before the change).
  - `NoteRepositoryTest.restoreAllGivesAFreshIdWhenAnEarlierNoteOfTheBatchTookTheOldId`: the fresh id of the first note of a batch is the old id of the second, which then also gets a fresh id with its tag, and every note keeps its uid.
  - `NoteDeletionTest.undoOfSeveralNotesRestoresThemAllWhenANewNoteTookADeletedId`: a batch undo restores the note with a free id under that id and the note whose id was taken under a fresh id with its tag (failed before the change).
  - `ToolWindowKeyboardTest.testUndoRestoresEveryNoteAndTagWhenANoteCreatedMeanwhileTookADeletedId`: Delete with two rows selected, a note created before Undo takes one of the ids, and the Undo action of the notification brings both back to the list with their tag and reports no failure (timed out before the change).
  - The existing `undoTwiceFailsTheSecondTime`, `restoreOfAnExistingIdFailsAndChangesNothing` and `undoOfSeveralNotesRestoresNoneWhenOneCannotBeRestored` still pass, so a restore of a note that is already back still fails and rolls back.
