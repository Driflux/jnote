package io.github.driflux.jnote.ai

import io.github.driflux.jnote.db.Database
import io.github.driflux.jnote.db.NoteRepository
import io.github.driflux.jnote.db.SearchRepository
import io.github.driflux.jnote.db.TagRepository
import io.github.driflux.jnote.model.AnchorUpdate
import io.github.driflux.jnote.model.NewNote
import io.github.driflux.jnote.model.Note
import io.github.driflux.jnote.model.NoteKind
import io.github.driflux.jnote.model.NoteStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

class NoteImporterTest {
    private lateinit var dir: Path
    private lateinit var db: Database
    private lateinit var notes: NoteRepository
    private lateinit var tags: TagRepository
    private var now = 1_000L

    @Before fun setUp() {
        dir = Files.createTempDirectory("jnote-import")
        db = Database(dir.resolve("jnote.db"))
        notes = NoteRepository(db) { now }
        tags = TagRepository(db)
    }

    @After fun tearDown() {
        db.close()
        dir.toFile().deleteRecursively()
    }

    private val importer get() = NoteImporter(db) { now }

    private fun NoteImporter.importNow(notes: List<FormatNote>, checkCanceled: () -> Unit = {}): CompletableFuture<ImportResult> =
        plan(notes).thenCompose { apply(it, checkCanceled) }

    private val anchor = FormatAnchor("github.com/org/repo", "src/A.kt", 3, 5, "A", "a\nb\nc")

    private fun all(): List<Note> = notes.list(null, allProjects = true).get()

    private fun tagsOf(note: Note) = tags.tagsOf(note.id).get().map { it.name }

    private fun existingCode(): Note {
        val note = notes.create(
            NewNote.code("github.com/org/repo", "src/A.kt", 3, 5, "old", body = "old body", className = "A", snapshot = "a\nb\nc",
                aiSource = "Claude", sourceUrl = "https://x", prompt = "p"),
        ).get()
        tags.replaceTags(note.id, listOf("keep", "drop")).get()
        return note
    }

    private fun sameAs(note: Note, tagNames: List<String>) = FormatNote(
        uid = note.uid, title = note.title, body = note.body, tags = tagNames,
        anchor = note.relPath?.let { FormatAnchor(note.project!!, it, note.startLine!!, note.endLine!!, note.className, note.snapshot) },
        aiSource = note.aiSource, sourceUrl = note.sourceUrl, prompt = note.prompt,
    )

    @Test fun createsNotesWithAndWithoutUidAndRegistersTags() {
        now = 5_000
        val result = importer.importNow(
            listOf(
                FormatNote(uid = "given-uid", title = "code", body = "b", tags = listOf("new", "tags"), anchor = anchor, aiSource = "Claude"),
                FormatNote(uid = null, title = "free"),
            ),
        ).get()

        assertEquals(ImportResult(created = 2, updated = 0, unchanged = 0), result)
        val code = notes.getByUid("given-uid").get()!!
        assertEquals(NoteKind.CODE, code.kind)
        assertEquals(NoteStatus.OK, code.status)
        assertEquals(listOf(3, 5), listOf(code.startLine, code.endLine))
        assertEquals("a\nb\nc", code.snapshot)
        assertEquals(5_000L, code.createdAt)
        assertEquals(listOf("new", "tags"), tagsOf(code))
        assertEquals(listOf("new", "tags"), tags.list().get().map { it.name })
        val free = all().single { it.title == "free" }
        assertEquals(NoteKind.FREE, free.kind)
        assertTrue(free.uid.isNotBlank())
    }

    @Test fun updateReplacesTheWholeNoteAndClearsLeftOutFields() {
        val existing = existingCode()
        now = 9_000
        val incoming = FormatNote(uid = existing.uid, title = "new title", tags = listOf("keep"), anchor = anchor)

        assertEquals(ImportResult(0, 1, 0), importer.importNow(listOf(incoming)).get())

        val updated = notes.get(existing.id).get()!!
        assertEquals(
            existing.copy(title = "new title", body = "", aiSource = null, sourceUrl = null, prompt = null, updatedAt = 9_000),
            updated,
        )
        assertEquals(listOf("keep"), tagsOf(updated))
        assertTrue("dropped tags stay in the dictionary", "drop" in tags.list().get().map { it.name })
    }

    @Test fun identicalItemIsUnchangedAndNotWritten() {
        val existing = existingCode()
        now = 9_000

        assertEquals(ImportResult(0, 0, 1), importer.importNow(listOf(sameAs(existing, listOf("drop", "keep")))).get())

        assertEquals(existing, notes.get(existing.id).get())
    }

    @Test fun planClassifiesAndFlagsEmptiedBodyAndTags() {
        val existing = existingCode()
        val retitled = existingCode()
        val emptied = existingCode()
        val plan = importer.plan(
            listOf(
                FormatNote(uid = "fresh", title = "new"),
                sameAs(existing, listOf("keep", "drop")),
                sameAs(retitled, listOf("keep", "drop")).copy(title = "retitled"),
                sameAs(emptied, listOf("keep", "drop")).copy(body = "", tags = emptyList()),
            ),
        ).get()

        assertEquals(1, plan.creates.size)
        assertEquals(1, plan.unchanged.size)
        assertEquals(listOf(false to false, true to true), plan.updates.map { it.emptiedBody to it.emptiedTags })
        assertEquals(retitled, plan.updates.first().existing)
        assertEquals("plan writes nothing", setOf(existing, retitled, emptied), all().toSet())
    }

    @Test fun locationStatusIsKeptOnlyWhileTheLocationIsTheSame() {
        val existing = existingCode()
        notes.updateAnchors(listOf(AnchorUpdate(existing.uid, "src/A.kt", 3, 5, NoteStatus.APPROX))).get()
        val same = sameAs(existing, listOf("keep"))

        importer.importNow(listOf(same.copy(anchor = anchor.copy(snapshot = "changed")))).get()
        assertEquals(NoteStatus.APPROX, notes.get(existing.id).get()!!.status)

        importer.importNow(listOf(same.copy(anchor = anchor.copy(startLine = 4)))).get()
        assertEquals(NoteStatus.OK, notes.get(existing.id).get()!!.status)
    }

    @Test fun codeNoteCanBecomeAFreeNote() {
        val existing = existingCode()

        importer.importNow(listOf(FormatNote(uid = existing.uid, title = "now free"))).get()

        val updated = notes.get(existing.id).get()!!
        assertEquals(NoteKind.FREE, updated.kind)
        assertEquals(listOf(null, null, null, null), listOf(updated.project, updated.relPath, updated.startLine, updated.snapshot))
    }

    @Test fun importNeverDeletesNotesLeftOutOfTheDocument() {
        val existing = existingCode()

        importer.importNow(emptyList()).get()
        importer.importNow(listOf(FormatNote(uid = null, title = "other"))).get()

        assertTrue(all().any { it.id == existing.id })
    }

    @Test fun everyCopyOfAUidRepeatedInTheBatchIsSkippedAndReported() {
        val existing = existingCode()
        val first = sameAs(existing, listOf("keep")).copy(body = "added")
        val second = sameAs(existing, listOf("keep")).copy(body = "")
        val twinA = FormatNote(uid = "twin", title = "a")
        val twinB = FormatNote(uid = "twin", title = "b")
        val other = FormatNote(uid = "other", title = "other")
        val batch = listOf(first, twinA, other, second, twinB)

        val plan = importer.plan(batch).get()
        assertEquals(listOf(other), plan.items.map { it.note })
        assertEquals(listOf(first, twinA, second, twinB), plan.skippedDuplicates)

        val result = importer.apply(plan).get()

        assertEquals(ImportResult(created = 1, updated = 0, unchanged = 0), result)
        assertEquals("old body", notes.getByUid(existing.uid).get()!!.body)
        assertEquals(null, notes.getByUid("twin").get())
        assertEquals("other", notes.getByUid("other").get()!!.title)
    }

    @Test fun planWithoutRepeatedUidsSkipsNothing() {
        val plan = importer.plan(listOf(FormatNote(uid = "a", title = "a"), FormatNote(uid = null, title = "x"), FormatNote(uid = null, title = "y"))).get()

        assertEquals(3, plan.items.size)
        assertTrue(plan.skippedDuplicates.isEmpty())
    }

    @Test fun applyDecidesAgainAtApplyTime() {
        val existing = existingCode()
        val incoming = sameAs(existing, emptyList()).copy(title = "edited")
        val plan = importer.plan(listOf(incoming, FormatNote(uid = "later", title = "created elsewhere"))).get()
        assertEquals(1, plan.updates.size)
        notes.delete(existing.id).get()
        importer.importNow(listOf(FormatNote(uid = "later", title = "created elsewhere"))).get()

        assertEquals(ImportResult(1, 0, 1), importer.apply(plan).get())

        assertEquals("edited", notes.getByUid(existing.uid).get()!!.title)
        assertEquals(1, all().count { it.uid == "later" })
    }

    @Test fun cancelRollsBackEverything() {
        val existing = existingCode()
        var seen = 0
        try {
            importer.importNow(
                listOf(FormatNote(uid = null, title = "first"), sameAs(existing, emptyList()).copy(title = "second")),
            ) { if (++seen == 2) throw CancellationException() }.get()
            fail("expected cancellation")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is CancellationException)
        }

        assertEquals(listOf(existing), all())
        assertEquals(listOf("drop", "keep"), tagsOf(existing))
    }

    @Test fun cancelDuringPlanningStopsItAndLeavesTheDatabaseUsable() {
        var seen = 0
        try {
            importer.plan(listOf(FormatNote(uid = null, title = "first"), FormatNote(uid = null, title = "second"))) {
                if (++seen == 2) throw CancellationException()
            }.get()
            fail("expected cancellation")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is CancellationException)
        }

        assertEquals(2, seen)
        assertEquals(emptyList<Note>(), all())
        assertEquals(ImportResult(1, 0, 0), importer.importNow(listOf(FormatNote(uid = null, title = "after"))).get())
    }

    @Test fun cancelDuringTheLastWriteStillRollsBack() {
        var seen = 0
        try {
            importer.importNow(listOf(FormatNote(uid = null, title = "only", tags = listOf("t")))) { if (++seen == 2) throw CancellationException() }.get()
            fail("expected cancellation")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is CancellationException)
        }

        assertEquals(emptyList<Note>(), all())
        assertEquals(emptyList<String>(), tags.list().get().map { it.name })
    }

    @Test fun sqlErrorRollsBackEarlierItemsAndTheConnectionStaysUsable() {
        db.submit { c ->
            c.createStatement().use {
                it.execute("CREATE TEMP TRIGGER boom BEFORE INSERT ON note WHEN new.title = 'boom' BEGIN SELECT RAISE(ABORT, 'boom'); END")
            }
        }.get()
        try {
            importer.importNow(listOf(FormatNote(uid = null, title = "first", tags = listOf("t")), FormatNote(uid = null, title = "boom"))).get()
            fail("expected failure")
        } catch (_: ExecutionException) {
        }
        assertEquals(emptyList<Note>(), all())
        assertEquals(emptyList<String>(), tags.list().get().map { it.name })

        assertEquals(ImportResult(1, 0, 0), importer.importNow(listOf(FormatNote(uid = null, title = "after"))).get())
    }

    @Test fun fieldsEmptiedAfterThePreviewStopTheImport() {
        val existing = notes.create(NewNote.free("plain")).get()
        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "retitled"))).get()
        assertEquals(listOf(false to false), plan.updates.map { it.emptiedBody to it.emptiedTags })
        notes.update(existing.copy(body = "written meanwhile")).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }
        assertEquals("written meanwhile", notes.get(existing.id).get()!!.body)

        val again = importer.plan(plan.items.map { it.note }).get()
        assertEquals(listOf(true to false), again.updates.map { it.emptiedBody to it.emptiedTags })
        assertEquals(ImportResult(0, 1, 0), importer.apply(again).get())
    }

    @Test fun anItemPlannedAsUnchangedThatBecomesAnUpdateStopsTheImport() {
        val existing = notes.create(NewNote.free("same")).get()
        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "same"))).get()
        assertEquals(1, plan.unchanged.size)
        notes.update(existing.copy(title = "edited meanwhile")).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }
        assertEquals("edited meanwhile", notes.get(existing.id).get()!!.title)

        val again = importer.plan(plan.items.map { it.note }).get()
        assertEquals(1, again.updates.size)
        assertEquals(ImportResult(0, 1, 0), importer.apply(again).get())
    }

    @Test fun aCreateThatBecomesAnUpdateStaysAdvisory() {
        val plan = importer.plan(listOf(FormatNote(uid = "late-uid", title = "imported"))).get()
        assertEquals(1, plan.creates.size)
        importer.importNow(listOf(FormatNote(uid = "late-uid", title = "made elsewhere"))).get()

        assertEquals(ImportResult(0, 1, 0), importer.apply(plan).get())
    }

    @Test fun anUpdateBuiltFromTheStoredRevisionIsApplied() {
        val existing = existingCode()
        now = 9_000

        val result = importer.importNow(listOf(sameAs(existing, listOf("keep")).copy(title = "retitled", baseUpdatedAt = existing.updatedAt))).get()

        assertEquals(ImportResult(0, 1, 0), result)
        assertEquals("retitled", notes.get(existing.id).get()!!.title)
    }

    @Test fun anUpdateBuiltBeforeAnEditIsSkippedAndTheRestIsImported() {
        val existing = existingCode()
        val base = existing.updatedAt
        now = 2_000
        notes.update(existing.copy(body = "edited in the IDE")).get()
        now = 9_000

        val plan = importer.plan(
            listOf(
                sameAs(existing, listOf("keep")).copy(title = "from an old row", baseUpdatedAt = base),
                FormatNote(uid = null, title = "new one"),
            ),
        ).get()

        assertEquals("edited in the IDE", plan.conflicts.single().current!!.body)
        assertEquals(ImportResult(1, 0, 0), importer.apply(plan).get())
        val kept = notes.get(existing.id).get()!!
        assertEquals("old" to "edited in the IDE", kept.title to kept.body)
        assertEquals(2_000L, kept.updatedAt)
        assertEquals(listOf("drop", "keep"), tagsOf(kept).sorted())
    }

    @Test fun anUpdateForADeletedNoteDoesNotRecreateIt() {
        val existing = notes.create(NewNote.free("gone")).get()
        notes.delete(existing.id).get()

        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "gone", baseUpdatedAt = existing.updatedAt))).get()

        assertEquals(listOf<Note?>(null), plan.conflicts.map { it.current })
        assertEquals(ImportResult(0, 0, 0), importer.apply(plan).get())
        assertEquals(emptyList<Note>(), all())
    }

    @Test fun aNoteEditedAfterThePreviewStopsTheImportAndThenIsSkipped() {
        val existing = notes.create(NewNote.free("plain")).get()
        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "retitled", baseUpdatedAt = existing.updatedAt))).get()
        assertEquals(1, plan.updates.size)
        now = 2_000
        notes.update(existing.copy(title = "edited meanwhile")).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }

        val again = importer.plan(plan.items.map { it.note }).get()
        assertEquals(1, again.conflicts.size)
        assertEquals(ImportResult(0, 0, 0), importer.apply(again).get())
        assertEquals("edited meanwhile", notes.get(existing.id).get()!!.title)
    }

    @Test fun aNoteRestoredAfterThePreviewStopsTheImportAndThenIsUpdated() {
        val existing = notes.create(NewNote.free("plain")).get()
        notes.delete(existing.id).get()
        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "retitled", baseUpdatedAt = existing.updatedAt))).get()
        assertEquals(1, plan.conflicts.size)
        notes.restore(existing, emptyList()).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }

        val again = importer.plan(plan.items.map { it.note }).get()
        assertEquals(ImportResult(0, 1, 0), importer.apply(again).get())
        assertEquals("retitled", notes.get(existing.id).get()!!.title)
    }

    @Test fun aConflictWhoseNoteIsDeletedAfterThePreviewStopsTheImport() {
        val edited = notes.create(NewNote.free("edited")).get()
        val other = notes.create(NewNote.free("other")).get()
        now = 2_000
        notes.update(edited.copy(body = "meanwhile")).get()
        val plan = importer.plan(
            listOf(
                FormatNote(uid = edited.uid, title = "stale", baseUpdatedAt = edited.updatedAt),
                FormatNote(uid = other.uid, title = "retitled", baseUpdatedAt = other.updatedAt),
            ),
        ).get()
        assertEquals(listOf(false), plan.conflicts.map { it.current == null })
        notes.delete(edited.id).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }
        assertEquals("other", notes.get(other.id).get()!!.title)

        val again = importer.plan(plan.items.map { it.note }).get()
        assertEquals(listOf(true), again.conflicts.map { it.current == null })
        assertEquals(ImportResult(0, 1, 0), importer.apply(again).get())
        assertEquals(listOf("retitled"), all().map { it.title })
    }

    @Test fun aDocumentWrittenBeforeBaseUpdatedAtExistedStillUpsertsByUid() {
        val existing = notes.create(NewNote.free("exported")).get()
        now = 2_000
        notes.update(existing.copy(body = "edited after the export")).get()
        val legacy = """
            {
              "format_version": 1,
              "notes": [
                {"uid": "${existing.uid}", "kind": "FREE", "title": "from the old file", "body": "old", "tags": [],
                 "status": "OK", "created_at": "2026-11-20T08:15:00Z", "updated_at": "2026-11-21T10:02:41Z"},
                {"uid": "unknown-uid", "kind": "FREE", "title": "made from the old file"}
              ]
            }
        """.trimIndent()
        val decoded = NoteFormatCodec.decode(legacy) as DecodeResult.Decoded
        assertEquals(emptyList<SkippedItem>(), decoded.skipped)

        assertEquals(ImportResult(1, 1, 0), importer.importNow(decoded.notes).get())
        assertEquals(listOf("from the old file", "made from the old file"), all().map { it.title }.sorted())
    }

    @Test fun importsAreSearchableAndOldTextIsNot() {
        val existing = notes.create(NewNote.free("original wording")).get()
        importer.importNow(listOf(FormatNote(uid = existing.uid, title = "replacement text"), FormatNote(uid = null, title = "brand new entry"))).get()
        val search = SearchRepository(db)

        assertEquals(listOf(existing.id), search.search("replacement", null, allProjects = true).get())
        assertEquals(emptyList<Long>(), search.search("original", null, allProjects = true).get())
        assertEquals(1, search.search("brand new", null, allProjects = true).get().size)
    }

    @Test fun applyWaitsForAnotherProcessWriteLockAndDecidesAfterIt() {
        val other = Database(dir.resolve("jnote.db"))
        try {
            val plan = importer.plan(listOf(FormatNote(uid = "contested", title = "mine"))).get()
            assertEquals(1, plan.creates.size)
            other.submit { c ->
                c.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                c.prepareStatement(
                    "INSERT INTO note (uid, kind, title, body, status, created_at, updated_at) VALUES ('contested', 'FREE', 'theirs', '', 'OK', 1, 1)",
                ).use { it.executeUpdate() }
            }.get()

            val applying = importer.apply(plan)
            Thread.sleep(300)
            assertFalse("apply must wait for the other write lock", applying.isDone)
            other.submit { c -> c.createStatement().use { it.execute("COMMIT") } }.get()

            assertEquals(ImportResult(0, 1, 0), applying.get())
            assertEquals(listOf("mine"), all().map { it.title })
        } finally {
            other.close()
        }
    }

    @Test fun applyBacksUpTheDatabaseRightBeforeWritingAndOverwritesTheOldBackup() {
        val before = notes.create(NewNote.free("before first import")).get()
        val backup = dir.resolve("jnote.pre-import.bak")

        importer.importNow(listOf(FormatNote(uid = null, title = "first import"))).get()
        assertEquals(listOf(before.uid), backupUids(backup))

        importer.importNow(listOf(FormatNote(uid = null, title = "second import"))).get()
        assertEquals(2, backupUids(backup).size)
        assertEquals(
            "no temp file is left",
            listOf("jnote.db", "jnote.db-shm", "jnote.db-wal", "jnote.pre-import.bak"),
            Files.list(dir).use { s -> s.map { it.fileName.toString() }.sorted().toList() },
        )
    }

    @Test fun backupNamesDifferPerDatabaseFile() {
        assertEquals("jnote.pre-import.bak", backupName("jnote.db"))
        assertEquals("work.sqlite.nodb.pre-import.bak", backupName("work.sqlite"))
        assertEquals("work.pre-import.bak", backupName("work.db"))
        assertEquals("work.nodb.pre-import.bak", backupName("work"))
        assertNotEquals(backupName("work"), backupName("work.db"))
    }

    @Test fun backupIsReadableOnlyByTheOwner() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
        importer.importNow(listOf(FormatNote(uid = null, title = "x"))).get()

        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(dir.resolve("jnote.pre-import.bak")))
    }

    private class FakeAclView(private val owner: UserPrincipal, var entries: List<AclEntry>) : AclFileAttributeView {
        override fun name() = "acl"
        override fun getOwner() = owner
        override fun setOwner(owner: UserPrincipal) = error("owner must not change")
        override fun getAcl() = entries
        override fun setAcl(acl: List<AclEntry>) {
            entries = acl
        }
    }

    private val me = object : UserPrincipal { override fun getName() = "me" }

    private fun inheritedRead(): List<AclEntry> {
        val everyone = object : UserPrincipal { override fun getName() = "Everyone" }
        return listOf(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone).setPermissions(AclEntryPermission.READ_DATA).build())
    }

    @Test fun restrictingAFolderToTheOwnerPassesTheEntryToNewFiles() {
        val view = FakeAclView(me, inheritedRead())

        restrictToOwner(view)

        val only = view.entries.single()
        assertEquals(AclEntryType.ALLOW, only.type())
        assertEquals(me, only.principal())
        assertEquals(AclEntryPermission.entries.toSet(), only.permissions())
        assertEquals(setOf(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT), only.flags())
    }

    @Test fun backupInAFolderThatSharesReadAccessIsReadableOnlyByTheOwner() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("acl"))
        val everyone = try {
            dir.fileSystem.userPrincipalLookupService.lookupPrincipalByGroupName("Everyone")
        } catch (e: java.io.IOException) {
            org.junit.Assume.assumeNoException(e)
            return
        }
        val folder = Files.getFileAttributeView(dir, AclFileAttributeView::class.java)
        folder.acl = folder.acl + AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone)
            .setPermissions(AclEntryPermission.READ_DATA).setFlags(AclEntryFlag.FILE_INHERIT).build()
        val control = Files.createFile(dir.resolve("control.txt"))
        val inherited = Files.getFileAttributeView(control, AclFileAttributeView::class.java).acl.any { it.principal() == everyone }
        Files.delete(control)
        assertTrue("a new file in the folder is readable by Everyone", inherited)

        importer.importNow(listOf(FormatNote(uid = null, title = "x"))).get()

        val view = Files.getFileAttributeView(dir.resolve("jnote.pre-import.bak"), AclFileAttributeView::class.java)
        val only = view.acl.single()
        assertEquals(view.owner, only.principal())
        assertEquals(AclEntryType.ALLOW, only.type())
    }

    @Test fun cleanupRemovesOnlyWhatTheBackupCreated() {
        val outside = Files.createDirectories(dir.resolve("outside")).resolve("keep.txt").also { Files.writeString(it, "keep") }
        val probe = try {
            Files.createSymbolicLink(dir.resolve("probe"), outside.parent)
        } catch (e: UnsupportedOperationException) {
            org.junit.Assume.assumeNoException(e)
            return
        } catch (e: java.io.IOException) {
            org.junit.Assume.assumeNoException(e)
            return
        }
        Files.delete(probe)
        var work: Path? = null
        val plantLink = {
            if (work == null) {
                work = Files.list(dir).use { s -> s.filter { Files.isDirectory(it) && it.fileName.toString().startsWith("jnote-pre-import-") }.findFirst().orElse(null) }
                work?.let { Files.createSymbolicLink(it.resolve("link"), outside.parent) }
            }
        }

        importer.importNow(listOf(FormatNote(uid = null, title = "x")), plantLink).get()

        assertEquals("keep", Files.readString(outside))
        assertEquals(listOf("x"), all().map { it.title })
        assertTrue("a folder with a foreign entry is left in place", Files.isDirectory(work!!))
    }

    @Test fun backupIsTheStateRightBeforeThisImportEvenWhenAnotherProcessWroteMeanwhile() {
        val other = Database(dir.resolve("jnote.db"))
        try {
            val plan = importer.plan(listOf(FormatNote(uid = null, title = "mine"))).get()
            other.submit { c ->
                c.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                c.prepareStatement(
                    "INSERT INTO note (uid, kind, title, body, status, created_at, updated_at) VALUES ('theirs', 'FREE', 'theirs', '', 'OK', 1, 1)",
                ).use { it.executeUpdate() }
            }.get()

            val applying = importer.apply(plan)
            Thread.sleep(300)
            other.submit { c -> c.createStatement().use { it.execute("COMMIT") } }.get()
            applying.get()

            assertEquals(listOf("theirs"), backupUids(dir.resolve("jnote.pre-import.bak")))
        } finally {
            other.close()
        }
    }

    @Test fun anOutdatedPlanKeepsThePreviousBackup() {
        val existing = notes.create(NewNote.free("plain")).get()
        importer.importNow(listOf(FormatNote(uid = null, title = "first import"))).get()
        val backup = dir.resolve("jnote.pre-import.bak")
        assertEquals(listOf(existing.uid), backupUids(backup))
        val plan = importer.plan(listOf(FormatNote(uid = existing.uid, title = "retitled"))).get()
        notes.update(existing.copy(body = "written meanwhile")).get()

        try {
            importer.apply(plan).get()
            fail("expected PlanOutdatedException")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is PlanOutdatedException)
        }

        assertEquals(listOf(existing.uid), backupUids(backup))
    }

    @Test fun failedBackupImportsNothing() {
        Files.createDirectories(dir.resolve("jnote.pre-import.bak").resolve("blocker"))

        try {
            importer.importNow(listOf(FormatNote(uid = null, title = "never"))).get()
            fail("expected failure")
        } catch (_: ExecutionException) {
        }

        assertEquals(emptyList<Note>(), all())
    }

    @Test fun aJNoteDatabaseUsingTheBackupNameIsNotReplacedWhileOpenOrClosed() {
        val path = dir.resolve("jnote.pre-import.bak")
        val live = Database(path)
        val theirs = try {
            NoteRepository(live).create(NewNote.free("theirs")).get().also { assertBackupRefused(path) }
        } finally {
            live.close()
        }

        assertBackupRefused(path)
        assertEquals(emptyList<Note>(), all())
        val reopened = Database(path)
        try {
            assertEquals(listOf(theirs.uid), NoteRepository(reopened).list(null, allProjects = true).get().map { it.uid })
        } finally {
            reopened.close()
        }
    }

    @Test fun aFileThatIsNotABackupIsNotReplaced() {
        val path = dir.resolve("jnote.pre-import.bak")
        Files.writeString(path, "my own notes")

        assertBackupRefused(path)
        assertEquals("my own notes", Files.readString(path))
        assertEquals(emptyList<Note>(), all())
    }

    @Test fun aRollbackJournalSqliteDatabaseAtTheBackupNameIsNotReplaced() {
        val path = dir.resolve("jnote.pre-import.bak")
        org.sqlite.JDBC().connect("jdbc:sqlite:$path", java.util.Properties())!!.use { c ->
            c.createStatement().use { s ->
                s.execute("CREATE TABLE theirs (x TEXT)")
                s.execute("INSERT INTO theirs VALUES ('kept')")
            }
        }

        assertBackupRefused(path)
        assertEquals(emptyList<Note>(), all())
        org.sqlite.JDBC().connect("jdbc:sqlite:$path", java.util.Properties())!!.use { c ->
            c.createStatement().use { s -> s.executeQuery("SELECT x FROM theirs").use { assertTrue(it.next()); assertEquals("kept", it.getString(1)) } }
        }
    }

    @Test fun aFileCreatedAtTheBackupNameWhileTheBackupIsWrittenIsNotReplaced() {
        val path = dir.resolve("jnote.pre-import.bak")
        val plantOnceTheTempFileIsWritten = {
            val written = Files.walk(dir).use { s ->
                s.anyMatch { Files.isRegularFile(it) && dir.relativize(it).toString().startsWith("jnote-pre-import-") && Files.size(it) > 0 }
            }
            if (written && !Files.exists(path)) Files.writeString(path, "planted")
        }

        assertBackupRefused(path, plantOnceTheTempFileIsWritten)
        assertEquals("planted", Files.readString(path))
        assertEquals(emptyList<Note>(), all())
        assertEquals(
            "no temp file is left",
            listOf("jnote.db", "jnote.db-shm", "jnote.db-wal", "jnote.pre-import.bak"),
            Files.list(dir).use { s -> s.map { it.fileName.toString() }.sorted().toList() },
        )
    }

    @Test fun aBackupWrittenToAfterTheImportIsNotReplaced() {
        importer.importNow(listOf(FormatNote(uid = null, title = "first import"))).get()
        val path = dir.resolve("jnote.pre-import.bak")
        org.sqlite.JDBC().connect("jdbc:sqlite:$path", java.util.Properties())!!.use { c ->
            c.createStatement().use { it.execute("CREATE TABLE mine (x TEXT)") }
        }

        assertBackupRefused(path)
        assertEquals(listOf("first import"), all().map { it.title })
        org.sqlite.JDBC().connect("jdbc:sqlite:$path", java.util.Properties())!!.use { c ->
            c.createStatement().use { s -> s.executeQuery("SELECT count(*) FROM mine").use { assertTrue(it.next()) } }
        }
    }

    @Test fun aBackupWithAJournalBesideItIsNotReplaced() {
        importer.importNow(listOf(FormatNote(uid = null, title = "first import"))).get()
        val journal = dir.resolve("jnote.pre-import.bak-journal")
        Files.writeString(journal, "an unfinished change")

        assertJournalRefused(journal)
        assertEquals(listOf("first import"), all().map { it.title })
        assertTrue(Files.exists(dir.resolve("jnote.pre-import.bak")))
    }

    @Test fun aJournalLeftWithoutItsBackupStopsTheImport() {
        val journal = dir.resolve("jnote.pre-import.bak-journal")
        Files.writeString(journal, "left behind")

        assertJournalRefused(journal)
        assertEquals(emptyList<Note>(), all())
        assertFalse(Files.exists(dir.resolve("jnote.pre-import.bak")))
        assertEquals("left behind", Files.readString(journal))
    }

    private fun assertBackupRefused(path: Path, checkCanceled: () -> Unit = {}) {
        try {
            importer.importNow(listOf(FormatNote(uid = null, title = "never")), checkCanceled).get()
            fail("expected BackupInTheWayException")
        } catch (e: ExecutionException) {
            assertEquals(path.toRealPath(), (e.cause as BackupInTheWayException).path.toRealPath())
        }
    }

    private fun assertJournalRefused(journal: Path) {
        try {
            importer.importNow(listOf(FormatNote(uid = null, title = "never"))).get()
            fail("expected BackupJournalInTheWayException")
        } catch (e: ExecutionException) {
            assertEquals(journal.toRealPath(), (e.cause as BackupJournalInTheWayException).path.toRealPath())
        }
    }

    private fun backupUids(backup: Path): List<String> {
        val config = org.sqlite.SQLiteConfig().apply { setReadOnly(true) }
        return org.sqlite.JDBC().connect("jdbc:sqlite:$backup", config.toProperties())!!.use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT uid FROM note ORDER BY id").use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toList() }
            }
        }
    }

    @Test fun twoProcessesImportingTheSameNewUidsDoNotCollide() {
        val other = Database(dir.resolve("jnote.db"))
        try {
            val batch = (1..20).map { FormatNote(uid = "uid-$it", title = "note $it", tags = listOf("t$it")) }
            val runs = (1..5).flatMap { listOf(NoteImporter(db).importNow(batch), NoteImporter(other).importNow(batch)) }
            CompletableFuture.allOf(*runs.toTypedArray()).get()

            assertEquals(20, all().size)
            assertEquals(20, runs.sumOf { it.get().created })
        } finally {
            other.close()
        }
    }
}
