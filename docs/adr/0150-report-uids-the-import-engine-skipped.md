# 0150. Report uids the import engine skipped

- Status: Proposed
- Date: 2026-11-29
- Issue: #150
- PR: #159

## Context
`NoteImporter.plan` skips every copy of a uid that appears more than once in the batch and lists those notes in `ImportPlan.skippedDuplicates`. `ImportFlow` read neither the list nor its size. Today the list is always empty in the flow, because `ImportPreparation` already drops every uid that two documents share, and the codec drops a uid repeated inside one document. Two layers enforce the same rule, and if a notes list ever reached the engine without that preparation, the flow would drop notes without telling the user.

## Decision
- `ImportFlow` adds one `ImportProblem.RepeatedUid(uid)` per distinct uid in `skippedDuplicates` to the problems it already reports. The same list goes to the preview dialog (its "skipped" count), the "nothing to import" notification, and the "imported" notification. Like `DuplicateAcrossDocuments`, it counts one problem per uid, however many notes carried it. The notification still lists only the first ten problems, prepared-import problems first, so with many problems a repeated uid may appear only in the "...and N more" line.
- The flow merges the lists each time it shows them, from the prepared import and the current plan. A new preview after `PlanOutdatedException` reuses the prepared import, so it reports each uid once again rather than twice.
- `ImportPreparation` keeps its check. It sees what the engine cannot: the document names, and the uids of items the codec rejected. A valid note that shares its uid with a rejected item in another document stays skipped, as before.
- `ImportProblem` no longer declares `document` on the interface. Nothing read it through the interface, and the engine knows no document name for a repeated uid. Each document-level variant keeps its own `document` property.
- `ImportFlow` takes the preparation step as a constructor parameter (default `ImportPreparation::prepare`), like `importer` and `askApproval`. The tests use it to send a repeated uid past the preparation step.
- The merge lives in one private `ImportFlow.problems(prepared, plan)`, so the engine's skipped uids are reported alongside the document-stage problems in every path through the flow and no note drops silently.
- Tests pass a `prepare` that skips the document-stage checks (decode only), so a repeated uid reaches the engine.
- New strings `import.problem.repeatedUid` in the English and Korean bundles.

## Alternatives considered
- **Drop the check from `ImportPreparation` and let the engine skip the notes, with document names attached.** The engine only sees valid notes, so a note whose uid also belongs to a rejected item in another document would start to import. Carrying document names into the engine would change `FormatNote` or `plan`'s signature for a case the flow does not produce today. Rejected.
- **Keep `document` on the interface and give `RepeatedUid` an empty string.** It would put a value that means nothing behind a property every variant claims to have. Rejected.

## Consequences
- Pros
  - Every uid the engine skips shows up in the preview's skipped count and in the notification, whatever prepared the batch.
- Cons and what we accept
  - The rule still lives in two places. The engine copy is a safety net that the flow now reports instead of hiding.
  - A `RepeatedUid` message names no document.
- Follow-up work
  - None.
