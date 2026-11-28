# 0151. Never replace a live database that uses the backup file name

- Status: Proposed
- Date: 2026-11-29
- Issue: #151
- PR: #160

## Context
Before every import, `NoteImporter.backup()` writes the database with `VACUUM INTO` to a temp file and moves it over `<name>.pre-import.bak` with `REPLACE_EXISTING` (ADR 0017, intent.md section 10.3). The DB-path setting accepts any writable JNote database whatever its name. Another IDE could therefore use `jnote.pre-import.bak` as its live database. An import into `jnote.db` in the same folder would then replace that database. On Unix the other IDE keeps writing to the old inode, while the path now points at a different file.

## Decision
- **Every backup carries a marker bound to its last write.** After `VACUUM INTO` fills the temp file, `backup()` sets `PRAGMA application_id` on it. The high 16 bits are "JN". The low 16 bits are the file change counter (header offset 24) that the file will have after this one write, which raises the counter by one. The value lives in the SQLite header and changes nothing JNote reads.
- **Only a backup nobody touched since JNote wrote it is replaced.** `isReplaceableBackup` accepts a regular file (symlinks are not followed) with the SQLite magic string, header bytes 18 and 19 equal to 1 (rollback journal), and a marker that matches the current change counter. `VACUUM INTO` writes rollback-journal output even from a WAL database (checked with sqlite3 3.51 and by the tests with sqlite-jdbc 3.54). In rollback-journal mode SQLite raises the change counter on every committed write, and a journal-mode change also raises it (checked with sqlite3 3.51). So any other SQLite file fails for lack of the marker, a backup that someone opened in JNote fails because it became WAL, and a backup that someone changed afterwards, with any tool, fails because its counter moved. Right after writing the marker, `backup()` runs the same check on the temp file and fails the import if it does not pass, so a wrong counter prediction can never publish a backup that would block every later import.
- **The check runs right before publishing, and the move asks not to replace.** After the temp file is complete, `publish` first stops with `BackupJournalInTheWayException` if `<backup>-journal` exists, with or without a backup beside it: it may belong to a write in progress or be needed to recover one, and SQLite would try to roll a new backup back with a stale journal. Then it checks the backup path. If a file is there and passes the check, it deletes it. Anything else stops the import with `BackupInTheWayException`. Then `Files.move` runs without `REPLACE_EXISTING`. A file that is already there when the JDK looks makes it fail with `FileAlreadyExistsException`, which also becomes `BackupInTheWayException`. The import transaction has written nothing at that point, so it rolls back with no change.
- **The flow explains it.** `ImportFlow` shows "Cannot import notes" with the path and says no note changed. For a file in the way it says JNote cannot safely replace it and asks the user to move or rename it. For a journal it asks the user to let the program using that database finish or close it, and to delete the journal only if no program uses it and nothing should be recovered from it.
- **The setting reserves the name.** `DbPathChange.plan` rejects a path whose file name ends with `.pre-import.bak` (case-insensitive, as macOS and Windows file systems usually are) with the new reason `RESERVED_NAME`. For an existing file it also checks the name of the real path, so a symlink such as `alias.db` pointing at `jnote.pre-import.bak` is rejected too. It runs in the background after Apply, like the other file checks. `BACKUP_SUFFIX` in `NoteImporter.kt` is the one place that spells the suffix.
- The form check in `JNoteConfigurable` is unchanged. The Apply-time plan already reports the reason, and #108 is changing that class in parallel.

## Alternatives considered
- **Journal mode alone, with no marker.** It protects JNote databases, which are always WAL, but a rollback-journal SQLite file that another tool keeps at that name would still be replaced. Rejected.
- **Marker alone.** A user who restores by pointing JNote at the backup keeps the marker in a live database, which the next import could replace. Rejected. Requiring the rollback journal as well covers it.
- **Check once before `VACUUM INTO` and move with `REPLACE_EXISTING`.** A file created at the path during the backup would be replaced. Rejected.
- **Move with `ATOMIC_MOVE`.** On Unix the JDK implements it with `rename(2)`, which replaces an existing target whatever the options say. The plain move is still a rename within one folder, so a reader never sees a partial backup. Rejected.
- **Refuse when a `-wal` or `-shm` file sits next to the backup.** Those files exist only while a connection is open, so a closed database would still be replaced. Rejected.
- **Only reserve the name in the setting.** Settings saved before this change, or edited by hand, would still lose data. Rejected as the only guard. Kept as the first guard.

## Consequences
- Pros
  - At the moment of the check, an import replaces or deletes only a file that is a JNote backup nobody changed since it was written, with no journal beside it. Another IDE's database at that path, open or closed, and any SQLite file JNote did not write as a backup, are left alone, unless a process changes or creates a file at that path after the check, inside one of the windows below.
  - A user is told about the name clash when choosing the path, not at the first import.
- Cons and what we accept
  - Two windows remain: between the check and the delete of an old backup, and on Unix inside the JDK between its existence check and `rename(2)` (Windows uses `MoveFileEx` without the replace flag, which fails on an existing target). They are short, but their length is not bounded, because a process can be paused between two calls. Imports into the same database cannot race into them: each import writes the backup inside `BEGIN IMMEDIATE` on that database, so they run one at a time. Two databases whose names map to the same backup name (next item) take different locks and can race; then one import can fail with `NoSuchFileException` or `BackupInTheWayException`, or replace the backup the other just published. Otherwise what remains is a program outside JNote changing or creating a file at that exact path inside a window. The publish-time tests cover a file that appears during `VACUUM INTO`. A file that appears inside `publish` is not tested, because that would need a test hook in production code.
  - Between deleting the old backup and the move, a crash or a failed move leaves no backup. The database is unchanged at that point, so only the copy from before the previous import is lost.
  - Backups written before this change have no marker and block the next import until the user moves them. No release has shipped the backup yet.
  - Two database names can share one backup name: `work` and `work.nodb.db` in one folder both map to `work.nodb.pre-import.bak` under the naming rule in intent.md section 10.3. An import into either replaces the other's backup, as it did before this change, and two such imports running at once can make one of them stop with `BackupInTheWayException`. Only backups are affected, never a live database. Fixing it changes the agreed naming rule, so it is left to a separate issue.
  - A user who edits a backup by hand has to move it before the next import. The notification says which file to move.
  - The counter is compared on 16 bits, so a backup changed exactly a multiple of 65,536 times would pass.
  - Each backup adds one small header write to the temp file, and each import reads 72 bytes of the old backup, both on the DB thread.
  - The test helper that read backups through `Database` switched them to WAL. It now opens them read-only.
- Follow-up work
  - None.
