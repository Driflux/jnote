package io.github.driflux.jnote.ai

import com.intellij.openapi.diagnostic.thisLogger
import com.sun.nio.file.ExtendedOpenOption
import io.github.driflux.jnote.db.COLUMNS
import io.github.driflux.jnote.db.Database
import io.github.driflux.jnote.db.toNote
import io.github.driflux.jnote.model.Note
import io.github.driflux.jnote.model.NoteKind
import io.github.driflux.jnote.model.NoteStatus
import org.sqlite.JDBC
import org.sqlite.SQLiteConfig
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.sql.Connection
import java.util.EnumSet
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CompletableFuture

sealed interface PlannedItem {
    val note: FormatNote

    data class Create(override val note: FormatNote) : PlannedItem

    data class Update(override val note: FormatNote, val existing: Note, val emptiedBody: Boolean, val emptiedTags: Boolean) : PlannedItem

    data class Unchanged(override val note: FormatNote, val existing: Note) : PlannedItem

    data class Conflict(override val note: FormatNote, val current: Note?) : PlannedItem {
        init {
            requireNotNull(note.baseUpdatedAt) { "a conflict needs base_updated_at" }
        }
    }
}

data class ImportPlan(val items: List<PlannedItem>, val skippedDuplicates: List<FormatNote> = emptyList()) {
    val creates: List<PlannedItem.Create> get() = items.filterIsInstance<PlannedItem.Create>()
    val updates: List<PlannedItem.Update> get() = items.filterIsInstance<PlannedItem.Update>()
    val unchanged: List<PlannedItem.Unchanged> get() = items.filterIsInstance<PlannedItem.Unchanged>()
    val conflicts: List<PlannedItem.Conflict> get() = items.filterIsInstance<PlannedItem.Conflict>()
}

data class ImportResult(val created: Int, val updated: Int, val unchanged: Int)

internal const val BACKUP_SUFFIX = ".pre-import.bak"

internal fun backupName(dbFileName: String): String =
    if (dbFileName.endsWith(".db")) dbFileName.removeSuffix(".db") + BACKUP_SUFFIX else "$dbFileName.nodb$BACKUP_SUFFIX"

internal fun isReplaceableBackup(file: Path): Boolean {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false
    val header = sqliteHeader(file) ?: return false
    return header.get(18) == ROLLBACK_JOURNAL && header.get(19) == ROLLBACK_JOURNAL &&
        header.getInt(APPLICATION_ID_OFFSET) == backupMarker(header.getInt(CHANGE_COUNTER_OFFSET))
}

internal fun backupMarker(changeCounter: Int): Int = (BACKUP_MARKER shl 16) or (changeCounter and 0xFFFF)

private fun sqliteHeader(file: Path): ByteBuffer? {
    val header = ByteArray(APPLICATION_ID_OFFSET + 4)
    val read = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(header, 0, header.size) }
    if (read < header.size || !header.copyOf(SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) return null
    return ByteBuffer.wrap(header)
}

private val SQLITE_MAGIC = "SQLite format 3".toByteArray(Charsets.US_ASCII) + 0.toByte()
private const val ROLLBACK_JOURNAL: Byte = 1
private const val CHANGE_COUNTER_OFFSET = 24
private const val APPLICATION_ID_OFFSET = 68

private const val BACKUP_MARKER = 0x4A4E

internal fun restrictToOwner(file: AclFileAttributeView?) {
    val view = file ?: return
    view.acl = listOf(
        AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(view.owner)
            .setPermissions(EnumSet.allOf(AclEntryPermission::class.java))
            .build(),
    )
}

private const val TEMP_PREFIX = "jnote-pre-import-"

/** DB 폴더에 하위 폴더 없이 소유자만 열 수 있는 빈 임시 파일을 만든다. */
private fun createOwnerOnlyTempFile(folder: Path): Path {
    // ACL 뷰가 없으면(macOS, Linux) JDK가 rw------- 로 만든다
    if (Files.getFileAttributeView(folder, AclFileAttributeView::class.java) == null) return Files.createTempFile(folder, TEMP_PREFIX, ".tmp")
    val file = folder.resolve("$TEMP_PREFIX${UUID.randomUUID()}.tmp")
    // 공유를 막은 핸들을 쥔 채 ACL을 좁힌다. 폴더에서 상속된 읽기 권한으로 그 사이에 데이터 핸들을 열 수 없다
    val options = setOf(
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE,
        ExtendedOpenOption.NOSHARE_READ,
        ExtendedOpenOption.NOSHARE_WRITE,
        ExtendedOpenOption.NOSHARE_DELETE,
    )
    val channel = Files.newByteChannel(file, options)
    try {
        channel.use { restrictToOwner(Files.getFileAttributeView(file, AclFileAttributeView::class.java)) }
    } catch (e: Throwable) {
        runCatching { Files.deleteIfExists(file) }.exceptionOrNull()?.let(e::addSuppressed)
        throw e
    }
    return file
}

class BackupInTheWayException(val path: Path) : IOException("$path is not a JNote import backup")

class BackupJournalInTheWayException(val path: Path) : IOException("$path holds an unfinished SQLite change")

class PlanOutdatedException : IllegalStateException("notes changed since the preview; review the import again")

class NoteImporter(
    private val database: Database,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun plan(notes: List<FormatNote>, checkCanceled: () -> Unit = {}): CompletableFuture<ImportPlan> = database.submit { c ->
        c.autoCommit = false
        try {
            val repeated = notes.mapNotNull { it.uid }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            val (skipped, kept) = notes.partition { it.uid in repeated }
            ImportPlan(kept.map { note -> checkCanceled(); classify(c, note) }, skipped).also { c.commit() }
        } catch (e: Throwable) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = true
        }
    }

    fun apply(plan: ImportPlan, checkCanceled: () -> Unit = {}): CompletableFuture<ImportResult> = database.submit { c ->
        checkCanceled()
        c.createStatement().use { it.execute("BEGIN IMMEDIATE") }
        try {
            val classified = plan.items.map { planned ->
                checkCanceled()
                val item = classify(c, planned.note)
                if (item is PlannedItem.Update && (planned is PlannedItem.Unchanged || item.emptiesMoreThan(planned))) throw PlanOutdatedException()
                if (item.conflictKind() != planned.conflictKind()) throw PlanOutdatedException()
                item
            }
            backup(c, checkCanceled)
            var created = 0
            var updated = 0
            var unchanged = 0
            val now = clock()
            for (item in classified) {
                checkCanceled()
                when (item) {
                    is PlannedItem.Create -> {
                        insert(c, item.note, now)
                        created++
                    }
                    is PlannedItem.Update -> {
                        update(c, item.note, item.existing, now)
                        updated++
                    }
                    is PlannedItem.Unchanged -> unchanged++
                    is PlannedItem.Conflict -> Unit
                }
            }
            checkCanceled()
            c.createStatement().use { it.execute("COMMIT") }
            ImportResult(created, updated, unchanged)
        } catch (e: Throwable) {
            runCatching { c.createStatement().use { it.execute("ROLLBACK") } }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }

    private fun backup(c: Connection, checkCanceled: () -> Unit) {
        val file = c.createStatement().use { s ->
            s.executeQuery("PRAGMA database_list").use { rs ->
                var found: String? = null
                while (rs.next()) if (rs.getString("name") == "main") found = rs.getString("file")
                found
            }
        }
        if (file.isNullOrEmpty()) return
        val source = Paths.get(file)
        val backup = source.resolveSibling(backupName(source.fileName.toString()))
        val partial = createOwnerOnlyTempFile(source.toAbsolutePath().parent)
        try {
            val config = SQLiteConfig().apply {
                setReadOnly(true)
                setBusyTimeout(Database.BUSY_TIMEOUT_MS)
            }
            val reader = JDBC().connect("jdbc:sqlite:$source", config.toProperties()) ?: error("sqlite-jdbc rejected $source")
            reader.use { r ->
                r.prepareStatement("VACUUM INTO ?").use { s ->
                    s.setString(1, partial.toString())
                    s.execute()
                }
            }
            val marker = backupMarker(sqliteHeader(partial)!!.getInt(CHANGE_COUNTER_OFFSET) + 1)
            // 저널을 메모리에 둬서 DB 폴더의 ACL을 상속하는 -journal 파일을 만들지 않는다
            val markerConfig = SQLiteConfig().apply { setJournalMode(SQLiteConfig.JournalMode.MEMORY) }
            JDBC().connect("jdbc:sqlite:$partial", markerConfig.toProperties())!!.use { w ->
                w.createStatement().use { it.execute("PRAGMA application_id = $marker") }
            }
            check(isReplaceableBackup(partial)) { "the backup marker does not match the file it was written to" }
            checkCanceled()
            publish(partial, backup)
        } finally {
            removeWork(partial)
        }
    }

    private fun removeWork(partial: Path) {
        for (path in listOf(partial, partial.resolveSibling(partial.fileName.toString() + "-journal"))) {
            try {
                Files.deleteIfExists(path)
            } catch (e: IOException) {
                thisLogger().warn("Cannot remove $path left by the pre-import backup", e)
            }
        }
    }

    private fun publish(partial: Path, backup: Path) {
        val journal = backup.resolveSibling(backup.fileName.toString() + "-journal")
        if (Files.exists(journal, LinkOption.NOFOLLOW_LINKS)) throw BackupJournalInTheWayException(journal)
        if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
            if (!isReplaceableBackup(backup)) throw BackupInTheWayException(backup)
            Files.deleteIfExists(backup)
        }
        try {
            Files.move(partial, backup)
        } catch (_: FileAlreadyExistsException) {
            throw BackupInTheWayException(backup)
        }
    }

    private fun PlannedItem.conflictKind(): Boolean? = (this as? PlannedItem.Conflict)?.let { it.current == null }

    private fun PlannedItem.Update.emptiesMoreThan(planned: PlannedItem): Boolean {
        val seen = planned as? PlannedItem.Update
        return (emptiedBody && seen?.emptiedBody != true) || (emptiedTags && seen?.emptiedTags != true)
    }

    private fun classify(c: Connection, note: FormatNote): PlannedItem {
        val found = note.uid?.let { findByUid(c, it) }
        if (note.baseUpdatedAt != null && found?.updatedAt != note.baseUpdatedAt) return PlannedItem.Conflict(note, found)
        val existing = found ?: return PlannedItem.Create(note)
        val existingTags = tagNames(c, existing.id)
        if (sameContent(existing, existingTags, note)) return PlannedItem.Unchanged(note, existing)
        return PlannedItem.Update(
            note = note,
            existing = existing,
            emptiedBody = existing.body.isNotEmpty() && note.body.isEmpty(),
            emptiedTags = existingTags.isNotEmpty() && note.tags.isEmpty(),
        )
    }

    private fun sameContent(existing: Note, existingTags: Set<String>, note: FormatNote): Boolean {
        val anchor = note.anchor
        return existing.kind == note.kind &&
            existing.title == note.title &&
            existing.body == note.body &&
            existingTags == note.tags.toSet() &&
            existing.aiSource == note.aiSource &&
            existing.sourceUrl == note.sourceUrl &&
            existing.prompt == note.prompt &&
            existing.project == anchor?.project &&
            existing.relPath == anchor?.relPath &&
            existing.startLine == anchor?.startLine &&
            existing.endLine == anchor?.endLine &&
            existing.className == anchor?.className &&
            existing.snapshot == anchor?.snapshot
    }

    private fun insert(c: Connection, note: FormatNote, now: Long) {
        val anchor = note.anchor
        val id = c.prepareStatement(
            "INSERT INTO note (uid, kind, project, rel_path, class_name, start_line, end_line, snapshot, status, title, body, " +
                "ai_source, source_url, prompt, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        ).use { s ->
            var i = 1
            s.setString(i++, note.uid ?: UUID.randomUUID().toString())
            s.setString(i++, note.kind.name)
            s.setString(i++, anchor?.project)
            s.setString(i++, anchor?.relPath)
            s.setString(i++, anchor?.className)
            s.setObject(i++, anchor?.startLine)
            s.setObject(i++, anchor?.endLine)
            s.setString(i++, anchor?.snapshot)
            s.setString(i++, NoteStatus.OK.name)
            s.setString(i++, note.title)
            s.setString(i++, note.body)
            s.setString(i++, note.aiSource)
            s.setString(i++, note.sourceUrl)
            s.setString(i++, note.prompt)
            s.setLong(i++, now)
            s.setLong(i, now)
            s.executeUpdate()
            c.prepareStatement("SELECT last_insert_rowid()").use { q -> q.executeQuery().use { it.next(); it.getLong(1) } }
        }
        replaceTags(c, id, note.tags)
    }

    private fun update(c: Connection, note: FormatNote, existing: Note, now: Long) {
        val anchor = note.anchor
        val sameLocation = existing.project == anchor?.project && existing.relPath == anchor?.relPath &&
            existing.startLine == anchor?.startLine && existing.endLine == anchor?.endLine
        val status = if (note.kind == NoteKind.CODE && sameLocation) existing.status else NoteStatus.OK
        c.prepareStatement(
            "UPDATE note SET kind=?, project=?, rel_path=?, class_name=?, start_line=?, end_line=?, snapshot=?, status=?, " +
                "title=?, body=?, ai_source=?, source_url=?, prompt=?, updated_at=? WHERE id=?",
        ).use { s ->
            var i = 1
            s.setString(i++, note.kind.name)
            s.setString(i++, anchor?.project)
            s.setString(i++, anchor?.relPath)
            s.setString(i++, anchor?.className)
            s.setObject(i++, anchor?.startLine)
            s.setObject(i++, anchor?.endLine)
            s.setString(i++, anchor?.snapshot)
            s.setString(i++, status.name)
            s.setString(i++, note.title)
            s.setString(i++, note.body)
            s.setString(i++, note.aiSource)
            s.setString(i++, note.sourceUrl)
            s.setString(i++, note.prompt)
            s.setLong(i++, now)
            s.setLong(i, existing.id)
            s.executeUpdate()
        }
        replaceTags(c, existing.id, note.tags)
    }

    private fun replaceTags(c: Connection, noteId: Long, names: List<String>) {
        c.prepareStatement("DELETE FROM note_tag WHERE note_id = ?").use { s ->
            s.setLong(1, noteId)
            s.executeUpdate()
        }
        for (name in names) {
            c.prepareStatement("INSERT OR IGNORE INTO tag (name) VALUES (?)").use { s ->
                s.setString(1, name)
                s.executeUpdate()
            }
            c.prepareStatement("INSERT OR IGNORE INTO note_tag (note_id, tag_id) SELECT ?, id FROM tag WHERE name = ?").use { s ->
                s.setLong(1, noteId)
                s.setString(2, name)
                s.executeUpdate()
            }
        }
    }

    private fun findByUid(c: Connection, uid: String): Note? =
        c.prepareStatement("SELECT $COLUMNS FROM note WHERE uid = ?").use { s ->
            s.setString(1, uid)
            s.executeQuery().use { if (it.next()) it.toNote() else null }
        }

    private fun tagNames(c: Connection, noteId: Long): Set<String> =
        c.prepareStatement("SELECT t.name FROM note_tag nt JOIN tag t ON t.id = nt.tag_id WHERE nt.note_id = ?").use { s ->
            s.setLong(1, noteId)
            s.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) else null }.toSet() }
        }
}
