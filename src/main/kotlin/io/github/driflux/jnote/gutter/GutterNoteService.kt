package io.github.driflux.jnote.gutter

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.driflux.jnote.NotesChanged
import io.github.driflux.jnote.NotesChangedListener
import io.github.driflux.jnote.anchor.AnchorLines
import io.github.driflux.jnote.db.Database
import io.github.driflux.jnote.db.DatabaseClosedException
import io.github.driflux.jnote.db.DatabaseService
import io.github.driflux.jnote.db.NoteRepository
import io.github.driflux.jnote.db.TagRepository
import io.github.driflux.jnote.project.ProjectKeyService
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicBoolean

@Service(Service.Level.PROJECT)
internal class GutterNoteService(private val project: Project) : Disposable, PreviewSource {
    private val cache = FileNoteCache(::load)
    private val positions = NotePositions()
    private val bars = RangeBars(project)

    private var seenDatabase: DatabaseService.Current? = null
    private val failureReported = AtomicBoolean(false)

    @Volatile
    private var disposed = false

    init {
        val appBus = ApplicationManager.getApplication().messageBus.connect(this)
        appBus.subscribe(NotesChanged.TOPIC, NotesChangedListener { onNotesChanged() })
        appBus.subscribe(
            FileDocumentManagerListener.TOPIC,
            object : FileDocumentManagerListener {
                override fun beforeDocumentSaving(document: Document) = writeBack(document)
            },
        )
        project.messageBus.connect(this).subscribe(
            FileEditorManagerListener.FILE_EDITOR_MANAGER,
            object : FileEditorManagerListener {
                override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
                    if (source.isFileOpen(file)) return
                    val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return
                    writeBack(document)
                    positions.forget(document)
                    bars.forget(document)
                }
            },
        )
    }

    internal val isIdle: Boolean get() = cache.isIdle

    internal val rangeBars: RangeBars get() = bars

    internal fun attachGutterInteraction(document: Document) {
        if (!disposed) GutterAddNoteAttacher.attach(project, document, this, { disposed }, this)
    }

    internal fun notesCovering(document: Document, line: Int): PreviewNotes? {
        if (disposed) return null
        val file = FileDocumentManager.getInstance().getFile(document) ?: return null
        val relPath = AnchorLines.relativePath(project.basePath, file.path) ?: return null
        val loaded = cache.peek(relPath) ?: return null
        val database = loaded.database ?: return null
        if (loaded.notes.isEmpty()) return null
        val tracked = syncIfCurrent(document, relPath, database, loaded.notes) ?: return null
        val covering = NotePreviewText.covering(tracked, line + 1)
        return if (covering.isEmpty()) null else PreviewNotes(database, covering)
    }

    override fun notesAt(document: Document, line: Int): PreviewNotes? = notesCovering(document, line)

    internal fun isTracking(document: Document): Boolean = positions.isTracking(document)

    fun notesFor(file: VirtualFile, relPath: String): LoadedNotes? {
        if (disposed) return null
        // DB 관측과 캐시 항목 선택을 한 락에서 해, 늦은 패스가 새 DB 의 항목을 옛 DB 기준으로 바꾸지 못하게 한다.
        // lookup 은 로드를 제출만 하고 콜백은 캐시 실행기에서 돌므로 이 락 안에서 기다리는 일은 없다
        return synchronized(this) {
            val database = discardIfDatabaseChanged()
            cache.lookup(relPath, database, onChanged = { restart(file) }, onFailed = { failed(file, relPath, it) })
        }
    }

    /** 노트를 읽은 DB 가 이제 현재 DB 가 아니면 null. 늦은 패스는 아이콘도 바도 그리지 않는다. */
    fun track(document: Document, relPath: String, loaded: LoadedNotes): List<CachedNote>? {
        val database = loaded.database ?: return loaded.notes
        return syncIfCurrent(document, relPath, database, loaded.notes)
    }

    // discardIfDatabaseChanged 가 전환을 기록하고 추적을 비우는 락에서 현재 DB 를 확인한다.
    // 그 뒤의 전환은 다음 패스의 discard 가 이 락을 기다렸다가 추적을 비우므로, 늦은 결과가 새 DB 의 추적을 덮지 못한다
    private fun syncIfCurrent(document: Document, relPath: String, database: Database, notes: List<CachedNote>): List<CachedNote>? =
        synchronized(this) {
            if (DatabaseService.getInstance().current().database !== database) null else positions.sync(document, relPath, database, notes)
        }

    private fun writeBack(document: Document) {
        val writeBack = positions.writeBackFor(document) ?: return
        NoteRepository(writeBack.database).updateAnchors(writeBack.updates).whenComplete { changed, error ->
            val cause = if (error is CompletionException) error.cause ?: error else error
            when {
                cause == null -> {
                    positions.confirm(document, writeBack)
                    if (changed > 0) {
                        ApplicationManager.getApplication().invokeLater({
                            if (!disposed) ApplicationManager.getApplication().messageBus.syncPublisher(NotesChanged.TOPIC).notesChanged()
                        }, ModalityState.nonModal())
                    }
                }
                cause is DatabaseClosedException -> {}
                else -> ApplicationManager.getApplication().invokeLater({
                    if (!disposed) GutterNotifier.saveFailed(project, writeBack.relPath, cause)
                }, project.disposed)
            }
        }
    }

    private fun discardIfDatabaseChanged(): Database? {
        synchronized(this) {
            // 락 밖에서 읽으면 늦게 들어온 패스가 옛 DB 를 다시 기록하고 새 DB 의 추적을 비울 수 있다
            val now = DatabaseService.getInstance().current()
            val seen = seenDatabase
            val same = seen != null && seen.path == now.path && (seen.database == null || seen.database === now.database)
            seenDatabase = now
            if (same) return now.database
            cache.clear()
            positions.clear()
            failureReported.set(false)
            return now.database
        }
    }

    private fun onNotesChanged() {
        cache.invalidate()
        failureReported.set(false)
        ApplicationManager.getApplication().invokeLater({
            if (disposed) return@invokeLater
            for (file in FileEditorManager.getInstance(project).openFiles) {
                val relPath = AnchorLines.relativePath(project.basePath, file.path) ?: continue
                if (cache.contains(relPath)) notesFor(file, relPath)
            }
        }, project.disposed)
    }

    private fun load(relPath: String): CompletableFuture<LoadedNotes> =
        CompletableFuture.supplyAsync({ project.service<ProjectKeyService>().resolve().key }, AppExecutorUtil.getAppExecutorService())
            // 키 조회가 먼저 끝나면 thenCompose 는 붙이는 스레드(서비스 락을 잡은 notesFor, EDT 일 수 있다)에서 돌므로 앱 실행기에서 돌게 한다
            .thenComposeAsync({ key ->
                val databases = DatabaseService.getInstance()
                if (databases.openDatabaseOrNull() == null && !Files.exists(databases.currentPath())) {
                    return@thenComposeAsync CompletableFuture.completedFuture(LoadedNotes(null, emptyList()))
                }
                val database = databases.database
                val notes = NoteRepository(database).listByPath(key, relPath)
                val tags = TagRepository(database).tagsByPath(key, relPath)
                notes.thenCombine(tags) { found, tagsByNote -> LoadedNotes(database, found.mapNotNull { CachedNote.of(it, tagsByNote[it.id].orEmpty()) }) }
            }, AppExecutorUtil.getAppExecutorService())

    private fun failed(file: VirtualFile, relPath: String, error: Throwable) {
        val cause = if (error is CompletionException) error.cause ?: error else error
        if (cause is DatabaseClosedException) {
            restart(file)
            return
        }
        if (!failureReported.compareAndSet(false, true)) return
        ApplicationManager.getApplication().invokeLater({
            if (!disposed) GutterNotifier.loadFailed(project, relPath, cause)
        }, project.disposed)
    }

    private fun restart(file: VirtualFile) {
        ApplicationManager.getApplication().invokeLater({
            if (disposed || !file.isValid) return@invokeLater
            PsiManager.getInstance(project).findFile(file)?.let { DaemonCodeAnalyzer.getInstance(project).restart(it) }
        }, project.disposed)
    }

    override fun dispose() {
        disposed = true
        cache.clear()
        positions.clear()
        bars.dispose()
    }
}