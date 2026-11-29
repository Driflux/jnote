# 0152. Make the pre-import backup owner-only on ACL file systems

- Status: Superseded (0175)
- Date: 2026-11-29
- Issue: #152
- PR: #161

## Context
The pre-import backup (ADR 0017, intent.md section 10.3) is a full copy of the notes database. `NoteImporter.backup()` created its temp file with `Files.createTempFile` next to the database and let `VACUUM INTO` fill it. On POSIX file systems `createTempFile` creates the file as `rw-------`, which `backupIsReadableOnlyByTheOwner` checks. On file systems with ACLs and no POSIX permissions (NTFS on Windows), the JDK passes no attributes and the file inherits the folder's ACL. A database kept in a shared folder whose own ACL was narrowed by hand would then get a backup that other users can read.

## Decision
- `backup()` first creates a private work folder next to the database with `Files.createTempDirectory`. On an ACL file system, `restrictToOwner` replaces the folder's ACL with one entry that allows every permission to the folder's owner SID, with `FILE_INHERIT` and `DIRECTORY_INHERIT`. Only then does it create the temp file inside the folder. The new file inherits only that entry, so no other user can open it at any point, not even while it is still empty. Setting the ACL directly on a temp file created in the shared folder would leave a moment in which a user with inherited read access could open a handle, and a later ACL change does not revoke an open handle.
- The temp file keeps the entry it inherited at creation. Nothing changes its ACL afterwards, so the Windows test that reads the published backup also checks the ACL the file was created with.
- The marker write from ADR 0151 and its `-journal` file happen inside the work folder too.
- `publish` renames the file to `<name>.pre-import.bak` on the same volume, which keeps its ACL.
- Cleanup, on success and on failure, deletes only what the backup created: the temp file, its `-journal`, and the then empty work folder. It never walks the folder, so an entry someone else put there (for example a link planted before the folder's ACL was narrowed) is not followed. A folder that cannot be removed is left in place and logged as a warning.
- When the file system has no ACL view (macOS and Linux default file systems), `restrictToOwner` does nothing. `createTempDirectory` (`rwx------`) and `createTempFile` (`rw-------`) already restrict the folder and the file.
- The principal is the owner SID of the new folder and file, the account that created them, rather than a lookup of `user.name`, which can fail for domain accounts.
- On Windows the test that plants a symlink in the work folder skips itself when the account may not create links.
- If setting an ACL fails, the backup fails and the import stops with nothing written. A backup that might be readable by others is not an acceptable fallback.

## Alternatives considered
- **Set the ACL on a temp file created directly in the database folder.** It leaves the handle window described above. It was the first version of this change and was replaced after review. Rejected.
- **Create the temp file with an `acl:acl` file attribute.** It needs the owner principal before the file exists, so a name lookup. As far as I can tell from the Windows inheritance rules, a creator-supplied DACL without the protected flag still receives the folder's inheritable entries, and the JDK does not expose that flag, so it may not close the window either. Inferred, not checked on Windows. Rejected.
- **Copy the database file's ACL to the backup.** It keeps whatever the user set on the database, including grants to others, and a database created in a shared folder inherits that folder's ACL too. Rejected.

## Consequences
- Pros
  - The backup on Windows is readable only by its owner SID, like on macOS and Linux, from the moment it exists.
- Cons and what we accept
  - Not run on Windows. The ACL entry is tested on macOS with a fake `AclFileAttributeView`. The end-to-end test adds an inheritable read entry for Everyone to the test folder, checks that a new file inherits it, then checks that the backup has only the owner entry. It is skipped unless the default file system has an ACL view, so it runs only on Windows, and also skipped where the group name "Everyone" does not resolve (localized Windows).
  - The JDK sets the ACL without the protected flag. If someone later changes the database folder's ACL and propagates it to existing children, Windows can add that folder's inheritable entries to the backup, and to a work folder that exists at that moment.
  - If Windows makes a group (for example Administrators) the owner of new objects, every account with that group's SID gets the access instead of the user alone.
  - Administrators can still take ownership. Encrypting the backup is out of scope.
  - The work folder adds a create and a delete per import, in the database folder. A work folder left behind by a crash or a foreign entry stays until the user deletes it.
  - Codex review found two Windows-only gaps that were not fixed here because they need a design choice and cannot be tested on macOS. First, a user who may change child ACLs through an inheritable grant on the database folder could open a handle on the work folder before `restrictToOwner` runs and keep the right to change its ACL. Creating the folder with an owner-only ACL from the start (an `acl:acl` attribute) needs the owner principal before the object exists and may still inherit the folder's entries. Second, a folder that grants file creation but not subdirectory creation makes `createTempDirectory` fail, so every import stops. A fix has to choose between a staging location outside the database folder (not on the same volume, so no atomic rename) and a creation-time ACL.
- Follow-up work
  - Decide on the two gaps above.
  - Run `NoteImporterTest` on Windows once, for example in CI.
