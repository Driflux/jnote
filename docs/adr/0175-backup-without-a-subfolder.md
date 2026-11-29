# 0175. Create the pre-import backup without a subfolder in the database folder

- Status: Proposed
- Date: 2026-11-29
- Issue: #175
- PR: #177

## Context
ADR 0152 made the pre-import backup owner-only on ACL file systems. `NoteImporter.backup()` created a private work folder next to the database with `Files.createTempDirectory`, narrowed the folder's ACL to its owner, and created the temp file inside it. NTFS separates the right to create files in a folder from the right to create subfolders. In a database folder that grants only the first, `createTempDirectory` fails and every import stops, although the backup before ADR 0152 worked there. ADR 0152 left this open, together with a second gap: another user could open a handle on the work folder before its ACL was narrowed.

The same split exists on macOS through an ACL entry (`chmod +a "everyone deny add_subdirectory"`). File creation still works there and `mkdir` fails with "Permission denied" (checked on macOS). The test uses it to reproduce the failure.

## Decision
- `backup()` creates the temp file directly in the database folder as `jnote-pre-import-<random>.tmp`. It creates no folder.
- Without an ACL view (macOS and Linux default file systems), `Files.createTempFile` creates the file as `rw-------`, as before.
- With an ACL view (NTFS on Windows), the file is created with `CREATE_NEW` and the JDK's `ExtendedOpenOption.NOSHARE_READ`, `NOSHARE_WRITE` and `NOSHARE_DELETE`, which open it with share mode 0. While that handle is open, Windows refuses every other open that asks for read, write or delete access, whatever the ACL grants. With the handle still open, `restrictToOwner` replaces the file's ACL with one entry that allows every permission to the file's owner SID. Only then is the handle closed and `VACUUM INTO` fills the file. A user who got read access through the folder's inheritable entries can open no data handle before the ACL is narrowed, and none after.
- The owner entry no longer carries inheritance flags, since it is set on a file.
- The marker write from ADR 0151 opens the temp file with `journal_mode=MEMORY`. In ADR 0152 its rollback journal was created inside the private folder. Now it would be created next to the database with the folder's inherited ACL and would hold the original first page of the backup. With the journal in memory, no such file is created. A test probe on macOS, with a folder ACL that denies file creation after the temp file existed, showed that the marker write succeeds with `MEMORY` and fails with the default journal mode for lack of a journal file (sqlite-jdbc 3.54.1).
- If creating the file fails, the import stops. If setting its ACL fails after the file was created, JNote tries to delete the file and the import stops. Either way nothing is written. A backup that might be readable by others is still not an acceptable fallback.
- Cleanup, on success and on failure, tries to delete only the temp file. A file that cannot be deleted is left in place and logged as a warning, as before. SQLite removes its own journal. JNote no longer deletes `<temp>-journal`, which ADR 0152 did so the work folder could be removed, because another program could create a file at that name once the temp file is listed in the folder.
- Kept from ADR 0152: the principal is the owner SID of the new file, `publish` renames the file on the same volume so it keeps its ACL, and nothing changes the ACL after creation.

## Alternatives considered
- **Keep the work folder and fall back to a temp file in the database folder, with its ACL set after creation, when the folder cannot be created.** It reopens the handle window from ADR 0152 in exactly the folders that take the fallback. Rejected.
- **Create the temp file with an `acl:acl` file attribute.** By the Windows inheritance rules, a creator-supplied DACL still receives the parent's inheritable entries unless the protected flag is set, and the JDK does not expose that flag. It also needs the owner principal before the file exists. Inferred from the Windows documentation, not run. Rejected, as in ADR 0152.
- **Stage the backup outside the database folder (the system temp folder or `~/.jnote`).** That folder may sit on another volume. The move then becomes a copy that creates the backup in the database folder with the folder's inherited ACL, and it is no longer a rename. Rejected.

## Consequences
- Pros
  - An import works in a database folder that allows file creation but not subfolder creation.
  - On Windows, the gap where a user with inherited read access opens a handle before the ACL is narrowed is closed for the file, and the work folder that had the same gap is gone.
  - One folder create and delete less per import.
- Cons and what we accept
  - Not run on Windows. Two Windows behaviors are inferred from the documentation. First, share mode 0 governs only read, write, execute and delete access. Second, the JDK sets the ACL with `SetFileSecurityW`, which needs only `WRITE_DAC` and `READ_CONTROL`, so it is not blocked by our own open handle. If the second is wrong, every import on NTFS stops with a sharing violation and nothing is written, so it fails safe. The Windows-only test `backupInAFolderThatSharesReadAccessIsReadableOnlyByTheOwner` exercises this path and would show it.
  - Share mode does not govern `READ_CONTROL`, `WRITE_DAC` or `WRITE_OWNER`. A user who holds the right to change permissions through an inheritable entry of the database folder can still open such a handle before `restrictToOwner` runs, then rewrite the ACL and read the file. ADR 0152 had the same gap on the work folder. Closing it needs the protected flag at creation, which the JDK does not offer.
  - `ExtendedOpenOption` lives in the `jdk.unsupported` module, which JDK 21 and the JetBrains Runtime ship. It is not a new dependency. The Unix file system provider rejects these options, which is why they are passed only when the folder has an ACL view.
  - A crash during the backup leaves a `jnote-pre-import-*.tmp` file in the database folder instead of a folder.
  - `VACUUM INTO` itself still creates a rollback journal for the temp file (the same probe showed it fails when no file can be created), and SQLite offers no way to keep it in memory for that statement. That journal is created next to the database with the folder's inherited ACL. SQLite does not journal pages beyond the original size of a database file, and the temp file is empty when `VACUUM INTO` starts, so the journal should hold no page of the backup. Inferred from the SQLite pager design, not checked byte by byte.
  - Another user who may both delete children of the database folder (`FILE_DELETE_CHILD`) and create files there can delete the temp file after the exclusive handle is closed, and put a file of their own with an ACL they can read at the same name before SQLite opens it. `VACUUM INTO` would then write the backup into their file. ADR 0152 had the same exposure: such a user could rename the private work folder away and create their own folder at its name before the temp file was created inside it. Such a user can also replace the live database while JNote does not have it open. Closing this would need SQLite to write through a handle that JNote opened, which sqlite-jdbc does not offer.
  - A journal that SQLite leaves behind after a crash stays in the database folder until the user deletes it. By the reasoning above it holds no page of the backup.
  - On macOS the JDK offers no `AclFileAttributeView`, so the temp file is not checked for native ACL entries. If the database folder carries an inheritable entry (for example `chmod +a "everyone allow read,file_inherit"`), the new file inherits it next to its `rw-------` mode (checked on macOS with `touch`: `ls -le` shows `group:everyone inherited allow read`). The work folder of ADR 0152 had the same inherited entries only if they also carried directory inheritance (unverified). This is open and tracked in the review of PR #177.
  - The cons in ADR 0152 about the missing protected flag, group owners and administrators taking ownership still apply.
- Follow-up work
  - Run `NoteImporterTest` on Windows once, for example in CI.
