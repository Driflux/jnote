# Gutter icons, range bars, hover preview

Gutter icon on a note start line (APPROX uses another icon; ORPHAN and NEEDS_RELOCATE draw none), a thin bar over multi-line ranges, a hover "+" to add, and a preview popup. All hover work reads only the in-memory per-file cache.

## Sub-features
- NoteLineMarkerProvider and chooser for several notes on one line
- "+" hover and drag-select range (GutterDrag)
- Preview popup with Edit / Open / Delete
- Cache clears on database switch (#166)

## How to get to it (user POV)
Open a file that has notes; hover the gutter.

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*Gutter*'`, `NoteLineMarkerProviderTest`, `FileNoteCacheTest`, `RangeBarSpecTest`, `NoteLineMarkerPassCostTest`.
- Perf: GutterHoverCostTest and NoteLineMarkerPassCostTest under `JNOTE_PERF=1`.
- Principle: no DB or file I/O on the EDT. A file with no notes costs one cache lookup (asserted in OpenValidationCostTest).

## Gotchas
- Real mouse hover in a running IDE is not driven by this harness; tests simulate editor mouse events.
