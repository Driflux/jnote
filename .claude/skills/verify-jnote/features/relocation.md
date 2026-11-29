# Relocation

Notes follow code when lines move: exact match after whitespace normalization, then about 80% similarity, then ORPHAN. Automatic only up to 5,000 lines; larger files only exact, otherwise NEEDS_RELOCATE.

## Sub-features
- Validation when a file opens (OpenValidationService)
- Manual "Relocate notes" action with progress (RelocateNotesAction/Task)
- File path recovery by file/class name (PathRecovery)
- APPROX mark cleared on confirm or edit

## How to get to it (user POV)
Open a file whose lines moved; or editor context menu "Relocate notes"; or navigate from the list.

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*Relocat*'`, `ExactMatcherTest`, `SimilarityMatcherTest`, `FileRelocationTest`, `OpenValidationServiceTest`, `PathRecoveryNamesTest`.
- Proof: statuses and line ranges written to the DB match the expected AnchorUpdate list.
- Perf: `JNOTE_PERF=1` run prints `JNOTE-PERF` lines for the 5,000-line / 20-note benchmark; compare with the baseline perf.txt.

## Gotchas
- The benchmark and cost tests only print timings and are skipped without `JNOTE_PERF=1` (that is why baseline shows 5 skipped).
- Refactors of matchers must keep the expected result lists identical, not only keep the tests green.
