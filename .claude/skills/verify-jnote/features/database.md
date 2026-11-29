# Database path, migrations, backup

Single SQLite file (default `~/.jnote/jnote.db`, WAL, single-thread executor), `PRAGMA user_version` migrations, lazy open, changeable path with a background copy/switch, WAL checkpoint.

## Sub-features
- Migrations table and the v_notes_export view
- Settings | Tools | JNote DB path change (DbPathChanger/Switcher/Task)
- Database copier and WAL checkpoint
- Project key from git origin (worktree via commondir, fallback to path)

## How to get to it (user POV)
Settings | Tools | JNote.

## Driving it with the harness
Preconditions: `verify.sh doctor` passes, no sandbox IDE is running, and a baseline exists (`verify.sh baseline`). Tests use temp directories and a temp SQLite file, so no seed data is needed.

- Tests: `./gradlew test --rerun --tests '*db.*'`, `./gradlew test --rerun --tests '*settings.*'`, `./gradlew test --rerun --tests '*project.*'`.
- Proof: schema version after migrating an old-version file; data survives a path switch; no leftover `-wal`/`-shm` handling errors.
- Real user data check: verify.sh test compares the SHA of `~/.jnote/jnote.db` before and after (must be equal).

## Gotchas
- A schema change needs a new migration entry plus a migration test (DEVELOPMENT.md). Never edit an existing entry.
- SqliteInSandboxTest guards that the native sqlite library loads inside the IDE classloader sandbox.
