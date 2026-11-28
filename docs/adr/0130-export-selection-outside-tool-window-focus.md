# 0130. Keep the note list selection available to Export Selected Notes outside the tool window

- Status: Proposed
- Date: 2026-11-29
- Issue: #130
- PR: #156

## Context
"Export Selected Notes" in Tools > JNote (ADR 0016, PR #81) read the selection from the `SELECTED_NOTES` data key. `JNotePanel` provided that key as a `UiDataProvider`, so the key was in the data context only while focus was inside the tool window. A user who selected notes in the list and then clicked into the editor found the menu item disabled, although the list still showed the selection.

## Decision
- A project-level light service `SelectedNotes` holds the list's current selection as a `@Volatile List<NoteSummary>`.
- `JNotePanel` writes it from its list selection listener whenever a user selection change ends (`!valueIsAdjusting`). While it re-renders the list (`renderingSelection`), the listener does not write. `render()` restores the selection, applies a pending selection request, and then writes the final selection once, so a background menu update never sees the empty selection of the model swap. The panel clears the holder in `dispose()`, so a closed list leaves nothing behind. A selection request queued on the EDT before `dispose()` checks `disposed` when it runs, so it cannot fill the holder again. The holder is published after the whole selection is settled because the menu update runs on a background thread and would otherwise see the empty selection of the model swap.
- `SelectedNotes` is the single source the export action reads, whichever component has focus.
- `ExportNotesAction` reads the holder of `e.project` in `update` (BGT) and `actionPerformed`, whatever has focus.
- The `SELECTED_NOTES` data key and the panel's `UiDataProvider` are removed. They had no other user, and the holder gives the same answer when the tool window has focus.

## Alternatives considered
- Keep the data key and fall back to the holder: two sources for the same value with no case where they differ.
- Read the list from the action through the tool window's content: the action's `update` runs on a background thread and would touch Swing state off the EDT.
- Leave the action enabled only in the tool window and document it: the issue is that the visible selection is ignored.

## Consequences
- Pros
  - The menu item follows the selection the user sees in the list, from the editor or anywhere else in the project frame.
- Cons and what we accept
  - The selection outlives the tool window's visibility: hiding the tool window keeps it, as the list itself does. Closing the panel clears it.
  - The holder assumes one list per project, which is what `JNoteToolWindowFactory` creates. With several panels the last selection change wins and the first dispose clears it.
- Follow-up work
  - None.
