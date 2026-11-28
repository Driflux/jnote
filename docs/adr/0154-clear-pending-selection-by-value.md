# 0154. Clear the pending note selection by value

- Status: Proposed
- Date: 2026-11-29
- Issue: #154
- PR: TBD

## Context
`NoteSelection.request` stores the requested note id in `PendingNoteSelection` so a Tool Window that is not ready yet can pick it up after its first load. `JNotePanel.selectAndClear` selects the row and then calls `PendingNoteSelection.clear(noteId)`, which must remove the request only when no newer request replaced it.

The id was held in an `AtomicReference<Long?>` and `clear` called `compareAndSet(noteId, null)`. `compareAndSet` compares references. `clear` receives a primitive `Long` and boxes it again, and `Long.valueOf` returns a cached object only for -128..127. For any other id the two boxes differ, the compare fails, and the request stays pending after it was handled.

The effect is visible. Once a database has 128 notes, a handled request for a note with a larger id stays pending. When the user then selects another row, the next list reload runs `render()`, which applies the stale request and moves the selection back to the old note. The new test reproduces this on the code before the fix: the selection after the reload was note 130, not the row the user picked. Since #130 the list selection also feeds Export Selected Notes, so the stale request can change what gets exported.

## Decision
- `clear` compares by value with `updateAndGet { if (it == noteId) null else it }`. Kotlin `==` on `Long?` calls `equals`, so any id matches its own value, and a newer request with a different id is left in place as before.
- The stored type stays `AtomicReference<Long?>`. `null` means no request. Only `clear` compared the stored value.
- No other `AtomicReference` of a boxed type in `src/main` uses `compareAndSet`. The other `compareAndSet` calls are on `AtomicBoolean`.

## Alternatives considered
- **`AtomicLong` with a sentinel such as 0 for no request.** It compares primitives, but it adds a magic value that every reader must know. Rejected.
- **Read, compare by value, then `compareAndSet` with the observed reference.** Correct, but it needs a retry loop that `updateAndGet` already gives. Rejected.

## Consequences
- Pros
  - A handled request is cleared for every id, so a reload no longer brings back an old selection.
- Cons and what we accept
  - None found.
- Follow-up work
  - #167 adds the uid to the request so a pending request does not select a note with the same id in another database.
