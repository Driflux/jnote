# 0167. Select requested notes by uid

- Status: Proposed
- Date: 2026-11-29
- Issue: #167
- PR: #170

## Context
The gutter icon click, the note chooser and Open in the gutter preview call `NoteSelection.request` to select a note in the Tool Window. When the Tool Window or its list is not ready, the request waits in `PendingNoteSelection` and `JNotePanel.render` applies it after a later load.

The request held only the numeric note id. Note ids are reused across databases and after a delete of the newest note (#109, `AnchorUpdate`). When the database was switched while a request waited, the panel loaded the new database's list and selected the note with the same id there, which is a different note. The new test reproduces it on the code before this change: a request for note 1 of the old database selected note 1 ("new database") of the database switched to. Open in the gutter preview checks that its database is current before it asks (ADR 0132), but it cannot cover a request that is already waiting.

## Decision
- A selection request names the note by its `uid` instead of its id. `NoteSelection.request(project, uid)`, `PendingNoteSelection` and the `NoteSelectRequested` topic carry the uid, and `JNotePanel` selects the row whose `summary.uid` matches.
- The three callers already hold the uid (`CachedNote.uid`, and the uid that `GutterNoteActions.open` checks).
- `PendingNoteSelection.clear` keeps the value compare from ADR 0154. `AtomicReference.compareAndSet` compares references for `String` as well.
- A request whose uid is not in the new list waits, as a request for a note outside the list already did. A later render whose list holds that uid selects the note and clears the request, and a newer request replaces it.
- `NoteSelectRequested.TOPIC` stays an application-level topic. It lets the editor side, for example a gutter icon click, change the Tool Window selection, and each panel ignores a request whose project is not its own.
- The uid is trusted as the note identity across database files. That is the premise of JSON format v1, whose import upserts by uid (intent.md section 10).

## Alternatives considered
- **Carry the id and the uid and match both.** It selects nothing more than the uid alone. A uid is a random UUID and identifies one note, and the id adds nothing once the uid matches. With both, a note whose id changed but whose uid stayed, as after an import into another database, would not be selected. Rejected.
- **Also carry the database instance and select only when the list came from it.** The issue suggested it. The panel does not record which database its list came from, so it needs a new field set in `load` and checked in `render`. A uid match already means the same note, including in a copy of the database or after an import that kept the uid. Rejected as not needed.

## Consequences
- Pros
  - A request that waits across a database switch never selects a row that only shares its id.
  - Selection follows the note identity used elsewhere since #109.
- Cons and what we accept
  - After a switch to a database that holds a note with the same uid, such as a copy of the old one, the waiting request selects that note. It is the same note.
  - A JSON file edited by hand can give an unrelated note a uid that exists in another database, because the import keeps any non-empty uid. A request waiting across a switch to that database selects the imported note. The import treats that note as the same one by uid, and the selection follows the same rule.
- Follow-up work
  - None.
