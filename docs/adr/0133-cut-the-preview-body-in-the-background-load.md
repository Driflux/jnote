# 0133. Cut the preview body in the background load

- Status: Proposed
- Date: 2026-11-29
- Issue: #133
- PR: #164

## Context
ADR 0023 (Hover preview) shows the note body in each preview card, cut at 8 lines or 500 characters. `NotePreviewPanel` built the card on the EDT from the full body held in `CachedNote.body`. It called `body.isNotBlank()`, then `NotePreviewText.body`, which runs `indexOfFirst` and `indexOfLast` over the whole string before the cap applies. A note whose body has long leading or trailing whitespace, which an AI import can produce, was scanned end to end on the EDT for every card.

Measured on this machine with a throwaway JUnit run of the two calls (median of 9): 1,000,000 whitespace characters cost 1.2 ms trailing and 2.2 ms leading per card, and 10,000,000 cost 11 ms and 22 ms. The cost is linear in the whitespace length, and a popup shows up to three cards.

## Decision
- `CachedNote` holds `bodyPreview` instead of `body`. `CachedNote.of` fills it with `NotePreviewText.body(note.body)`. `CachedNote.of` runs in `GutterNoteService.load`, which builds the cache off the EDT, next to the existing `snippetHead` cut.
- The `CachedNote` doc comment said the cache holds what the preview needs so hovering never re-reads the database, and now that the body is cut in the background load. `CachedNote` carries the title, body preview, tags, AI source, status, line range and snippet head for that reason (ADR 0023).
- `CachedNote.of` returns null for a FREE note because it has no anchor to put in the gutter. `SNIPPET_MAX_CHARS` (600) keeps a single very long line, such as minified code, from inflating the cache. `LineGroup.approxOnly` is true only when every note on the line is APPROX, so one exact note makes the line use the normal icon.
- The cut relies on `load` running off the EDT. `onNotesChanged` reaches `load` from the EDT through `notesFor`. With `thenCompose`, when the key lookup had already finished, its step ran on the EDT, and when both queries had also finished, `thenCombine` ran `CachedNote.of` there as well (Codex review of this PR). ADR 0132 (PR #163) moved that step to `thenComposeAsync` on the app executor for its own lock reason. With it, the database check, the query submits and `thenCombine` are attached on a pool thread, so the cut would run on a pool thread or the database thread. Codex review of the rebased PR found the database thread is still possible: the last query to finish attached the non-async `thenCombine` callback there, so `CachedNote.of` ran on the single SQLite worker and delayed queued saves and searches. `thenCombineAsync` on the app executor moves the cut to a pool thread in every case.
- `NotePreviewPanel` shows `bodyPreview` as it is and adds the body area only when it is not empty. The EDT no longer reads more than the cut text, at most 500 characters and an ellipsis.
- `NotePreviewText.body` keeps its algorithm. The full scan now runs in the background load, which already reads the whole body from SQLite into a string, so it adds work of the same order as the read.
- The field is renamed, not kept as `body`, so no reader takes the cut text for the full body. The preview was its only reader.

## Alternatives considered
- **Bound the scan inside `NotePreviewText.body`.** The trailing scan can be bounded by tracking the last non-blank character inside the cap. The leading scan cannot: the first visible character may come after any amount of whitespace, so a bound either drops the body or still reads up to the bound. `isNotBlank` in the panel has the same leading scan. Rejected for moving the whole cut off the EDT.
- **Keep the full body in `CachedNote` and add a second precomputed field.** The cache would hold every full body next to its preview, and nothing would read the full body. Rejected.

## Consequences
- Pros
  - Building a card does no work proportional to the body length on the EDT.
  - The per-file cache holds at most about 500 characters of body per note instead of the whole body.
- Cons and what we accept
  - No test checks the thread the cut runs on, for the `thenCombineAsync` step or the earlier ones. A test cannot order the futures without hooks into `load`.
  - `FileNoteCache` reports a change when the cached notes differ. An edit to the body that leaves `bodyPreview` and the other cached fields equal, such as a change past the cut that keeps the cut text and its ellipsis, no longer counts as a change, so it does not restart the daemon for that file. The icons, the range bars and the next preview would show the same thing, so nothing on screen goes stale.
  - The cut runs once per note on every cache load, including notes nobody hovers.
- Follow-up work
  - None.
