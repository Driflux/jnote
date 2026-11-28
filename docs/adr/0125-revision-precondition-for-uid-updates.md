# 0125. A revision precondition for uid updates

- Status: Proposed
- Date: 2026-11-29
- Issue: #125
- PR: #153

## Context
An import item with a known `uid` replaces that note (ADR 0017). The organize flow of the Claude Code skill (ADR 0021) reads rows from `v_notes_export`, builds updates from them, and writes them into the inbox. If the user edits or deletes one of those notes after the file is written and before they click Apply, Apply overwrites the newer edit or recreates the deleted note. The preview shows titles and counts, not field changes, so the user cannot see it. PR #104 only told the user to discard the file and ask again.

Format v1 (ADR 0016, `docs/ai-format.md`) lets an optional field be added without a new `format_version`, and intent.md section 10.3 fixes the uid upsert, the human gate, the no-delete rule, and "invalid items are skipped and reported".

## Decision
- **New optional item field `base_updated_at`.** An integer in epoch milliseconds, the `updated_at` of the note the update was built from, exactly as `v_notes_export` shows it. It is valid only with `uid`. A non-integer (a string, `5.0`) is `WRONG_TYPE`, a negative value or a value without `uid` is `INVALID`, and `null` counts as absent, like every other field.
- **Importer.** `NoteImporter.classify` turns an item whose `base_updated_at` differs from the stored note's `updated_at`, or whose note no longer exists, into a new `PlannedItem.Conflict(note, current)` (`current == null` means deleted). A conflict is never written. The rest of the document is imported, as with invalid items.
- **Apply re-checks.** Apply already classifies every item again under `BEGIN IMMEDIATE`. When an item changes between conflict and non-conflict since the preview (the note was edited or deleted after the preview, or a deleted note was restored by undo with its old `updated_at`), or a conflict changes its reason (changed versus missing), apply throws `PlanOutdatedException`, writes nothing, and the flow shows a new preview. So what the person approved is what gets written, and the result notification, which lists the previewed conflicts, matches what apply saw.
- **UI.** The preview lists conflicts as skipped, either "changed in JNote since it was read for this file" or "no longer in JNote", and counts them as skipped. The wording names what JNote can know: the stored `updated_at` differs, or no note has the `uid`; it does not claim when or how that happened. The list counts every skipped item and any conflict, but formats only the first ten, because the notification is built on the UI thread. A `Conflict` always carries `base_updated_at` (checked in its constructor) and means the note is either changed (`current` is the stored note) or gone (`current == null`); it is never written. The result or "nothing to import" notification lists them with their `uid` and title, and it is a warning.
- **Backward compatibility.** An item without `base_updated_at` takes the exact same path as before, so every existing file, export, and clipboard text imports unchanged. Export and copy as JSON do not write the field.
- **Spec and skill.** `docs/ai-format.md` documents the field, the rule, the row mapping (`updated_at` becomes `base_updated_at`), and the validation row, and its view-row example carries it. The skill's organize flow puts the row's `updated_at` into `base_updated_at`, and its step 6 tells the user that edited or deleted notes are skipped.
- **intent.md is not changed.** Documents without the field behave as section 10.3 says, and the agreed format version stays 1 under the versioning rule of ADR 0016. Section 10.3 states the upsert without the new precondition, so a one-line addition there would make the summary complete; that is left to the owner of intent.md (codex review of #153).

## Alternatives considered
- **Reuse the export-only `updated_at` as the precondition.** Exports already carry it, but import has always ignored it. Giving it meaning would change an existing field (a new `format_version` under ADR 0016), and every edited old export would suddenly be skipped. Rejected.
- **A content hash.** It would also catch the cases `updated_at` misses (below), but `sqlite3` has no hash function, so every agent would have to reproduce a canonical serialization of the row. Rejected as too error prone for agents.
- **A revision counter column.** Needs a migration, a new view column, and every write path, including tag renames that touch many notes, to bump it. Rejected as far larger than the problem.
- **Export writes `base_updated_at`.** Restoring an export into a new or different database would then skip every note as deleted. Rejected; the field is for update files built from the view.
- **Flag the conflict in the preview and let the person apply it anyway.** Adds a per-item choice to the dialog, and the person still cannot see the field differences that make the choice meaningful. Rejected in favor of skipping and asking the agent for a fresh file.
- **Create the note when `base_updated_at` is given but the `uid` is unknown (plain upsert).** That recreates the deleted note, the exact problem of the issue. Rejected.

## Consequences
- Pros
  - An organize file can no longer overwrite an edit that moved the note's `updated_at` (every edit in the note dialog and every import does) or bring back a note that is gone.
  - Old documents keep their meaning. No migration, no new dependency, one extra comparison per item on the DB thread.
- Cons and what we accept
  - `updated_at` does not move when a tag is renamed or deleted in the tag dictionary, or when relocation moves a note's lines, so those changes are not caught. The skill still re-reads whole rows before publishing and tells the user to discard the file in those cases.
  - A skipped item is lost; the user has to ask the agent again.
  - Two edits of a note in the same millisecond would look like one. Edits come from a person or an import, so this is not a practical case.
  - The skill is installed separately from the IntelliJ plugin, and a plugin build without this change ignores `base_updated_at` and upserts as before. No release exists yet (`0.1.0-SNAPSHOT`, no tag), and the inbox the skill writes to (#18) ships in the same first release as this field, so no released build reads the skill's files without honoring it. A development build from `main` between #99 and this PR would not.
- Follow-up work
  - None planned.
