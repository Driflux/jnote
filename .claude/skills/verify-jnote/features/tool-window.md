# Tool window

The JNote tool window lists notes, searches them, filters by kind and tag, shows details, and deletes with an undo notification.

## Sub-features
- Search (min 2 chars, FTS5 trigram + LIKE) and spinner only after about 300 ms
- Filters: all/code/free, current file only, AI notes only, tag chips
- Tag dictionary dialogs
- Detail panel with snippet viewer; copy as Markdown/JSON
- Keyboard: focus search, Enter to navigate, Delete to remove
- Delete is immediate with Undo

## How to get to it (user POV)
Right sidebar "JNote" tool window (not activated at startup).

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*JNoteToolWindowTest*'`, `SearchRepositoryTest`, `SearchQueryTest`, `TagRepositoryTest`, `TagSelectionTest`, `NoteDeletionTest`, `ToolWindowKeyboardTest`, `FocusRefreshTest`.
- Proof: list rows and DB state after delete and after undo (the undo restores under a fresh id when the old id was reused, ADR for #174).
- Perf: `NoteListBenchmarkTest` (see SKILL.md perf step).

## Gotchas
- The tool window must not load the DB until first use; JNoteToolWindowTest and the guards cover this.
- Selecting a note by uid after a database switch must pick the same note (#167).
