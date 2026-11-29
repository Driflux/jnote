# Add a note

A person attaches a note to selected code (CODE note) or writes a free note (query, memo).

## Sub-features
- Editor context menu "Add note" and `ctrl alt N` (AddNoteAction)
- Gutter "+" click and drag for a line range (see gutter.md)
- "+ New note" in the tool window (NewFreeNoteAction)
- Tags, AI source fields in the dialog (AddNoteDialog)

## How to get to it (user POV)
Select code in an editor, press `ctrl alt N`, fill the dialog, OK. Or tool window "+ New note".

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*AddNoteActionTest*'`, `AddNoteDialogTest`, `NoteSaverTest`, `NewFreeNoteActionTest`, `NoteDraftTest`.
- Proof of end state: the test asserts a row in the temp SQLite DB (anchor path relative to the project root, line range, snapshot, status OK) and that the notes-changed topic fired.
- Manual (optional, human-assisted): `./gradlew runIde`, set the DB path in Settings | Tools | JNote to a temp file first, then repeat the user path and inspect the file with `sqlite3 <tmp> "select uid,kind,status,start_line,end_line from notes"` (confirm column names with `.schema`).

## Gotchas
- A cancelled dialog or a project closed during the dialog must save nothing (covered by AddNoteActionTest).
- Saving runs in the background; never assert right after the call without waiting on the repository future.
