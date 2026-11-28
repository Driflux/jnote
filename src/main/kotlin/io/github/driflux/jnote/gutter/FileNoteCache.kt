package io.github.driflux.jnote.gutter

import com.intellij.util.concurrency.AppExecutorUtil
import io.github.driflux.jnote.db.Database
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** 한 파일의 노트와 그 노트를 실제로 읽은 DB. DB 파일이 없어 읽지 않았으면 database 는 null. */
internal class LoadedNotes(val database: Database?, val notes: List<CachedNote>)

internal class FileNoteCache(
    private val loader: (String) -> CompletableFuture<LoadedNotes>,
    private val callbackExecutor: Executor = AppExecutorUtil.getAppExecutorService(),
    private val maxFiles: Int = MAX_FILES,
) {
    private class Entry {
        var loaded: LoadedNotes? = null

        var version = -1
        var loading = false
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private var version = 0
    private val inFlight = AtomicInteger()

    val isIdle: Boolean get() = inFlight.get() == 0

    fun lookup(relPath: String, database: Database?, onChanged: () -> Unit, onFailed: (Throwable) -> Unit): List<CachedNote>? {
        var startVersion = -1
        val notes: List<CachedNote>?
        val entry: Entry
        synchronized(lock) {
            if (entries.size >= maxFiles && relPath !in entries) entries.clear()
            entry = entries.getOrPut(relPath) { Entry() }
            // 다른 DB 에서 읽은 항목은 없는 것으로 보고 지금 DB 에서 다시 읽는다
            if (entry.loaded?.database.let { it != null && it !== database }) {
                entry.loaded = null
                entry.version = -1
            }
            notes = entry.loaded?.notes
            if (!entry.loading && entry.version != version) {
                entry.loading = true
                startVersion = version
            }
        }
        if (startVersion >= 0) load(relPath, entry, startVersion, onChanged, onFailed)
        return notes
    }

    fun peek(relPath: String): LoadedNotes? = synchronized(lock) { entries[relPath]?.loaded }

    fun contains(relPath: String): Boolean = synchronized(lock) { relPath in entries }

    fun invalidate() {
        synchronized(lock) { version++ }
    }

    fun clear() {
        synchronized(lock) {
            version++
            entries.clear()
        }
    }

    private fun load(relPath: String, entry: Entry, startVersion: Int, onChanged: () -> Unit, onFailed: (Throwable) -> Unit) {
        inFlight.incrementAndGet()
        val future = try {
            loader(relPath)
        } catch (e: Throwable) {
            CompletableFuture.failedFuture(e)
        }
        future.whenCompleteAsync({ loaded, error ->
            try {
                finish(relPath, entry, startVersion, loaded, error, onChanged, onFailed)
            } finally {
                inFlight.decrementAndGet()
            }
        }, callbackExecutor)
    }

    private fun finish(
        relPath: String,
        entry: Entry,
        startVersion: Int,
        loaded: LoadedNotes?,
        error: Throwable?,
        onChanged: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        var reloadVersion = -1
        var changed = false
        synchronized(lock) {
            if (entries[relPath] !== entry) return
            if (startVersion != version) {
                reloadVersion = version
            } else {
                entry.version = startVersion
                entry.loading = false
                if (error == null) {
                    changed = entry.loaded?.notes.orEmpty() != loaded?.notes
                    entry.loaded = loaded
                }
            }
        }
        when {
            reloadVersion >= 0 -> load(relPath, entry, reloadVersion, onChanged, onFailed)
            error != null -> onFailed(error)
            changed -> onChanged()
        }
    }

    private companion object {
        const val MAX_FILES = 1000
    }
}
