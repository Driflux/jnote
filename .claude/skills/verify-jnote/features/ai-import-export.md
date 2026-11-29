# AI import / export / inbox

JSON format v1 with uid upsert, preview before apply, pre-import backup, inbox checked on tool window focus, copy as Markdown/JSON, read-only view v_notes_export. The plugin never calls an AI or the network.

## Sub-features
- Import from file / clipboard / `~/.jnote/inbox` (processed files move to `inbox/done/`)
- Export all / selected
- Preview dialog (new N, updated M), Apply or Cancel
- Backup `<name>.pre-import.bak` next to the DB
- `v_notes_export` contract
- Claude Code skill in `claude-plugin/`

## How to get to it (user POV)
Tools menu | JNote submenu; notification "N AI notes waiting".

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*ai.*'`, in particular `NoteImporterTest`, `ImportFlowTest`, `InboxTest`, `InboxCheckTest`, `NoteExporterTest`, `ExportViewContractTest`, `AiFormatDocTest`, `ClaudePluginTest`.
- Proof: rows upserted by uid, invalid items skipped with reasons, backup file exists, import never deletes notes.
- Doc contract: docs/ai-format.md is copied into resources and the skill; `./gradlew syncSkillSpec` after editing it.

## Gotchas
- Tests use temp inbox directories; they must never touch the real `~/.jnote/inbox` (the real-DB signature check in verify.sh covers the DB, not the inbox).
