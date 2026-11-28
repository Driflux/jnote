package io.github.driflux.jnote.db

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import java.nio.file.Path

@Service(Service.Level.APP)
class DatabaseService : Disposable {
    data class Current(val path: Path, val database: Database?)

    private val lock = Any()

    // 경로 변경과, 활성 경로를 읽고 그 판단에 기대는 작업을 직렬화한다. 순서는 항상 pathChange 다음 lock이다
    private val pathChange = Any()
    private var path: Path? = null
    private var current: Database? = null
    private var disposed = false

    private var firstDefault: Path? = null

    internal var defaultPath: () -> Path = DatabasePaths::default

    val database: Database
        get() = synchronized(lock) {
            check(!disposed) { "DatabaseService is disposed" }
            current ?: Database(path?.let { known -> { known } } ?: ::resolveDefault).also { current = it }
        }

    fun currentPath(): Path = synchronized(lock) { path } ?: resolveDefault()

    fun current(): Current {
        currentPath()
        return synchronized(lock) {
            check(!disposed) { "DatabaseService is disposed" }
            Current(checkNotNull(path), current)
        }
    }

    fun openDatabaseOrNull(): Database? = synchronized(lock) { current?.takeIf { it.isOpen } }

    /** [block]이 끝날 때까지 활성 경로가 바뀌지 않는다. [lock]을 잡지 않으므로 [database] 호출은 기다리지 않는다. */
    fun <T> withActivePath(block: (Path) -> T): T = synchronized(pathChange) { block(currentPath()) }

    fun replace(expected: Current, newPath: Path): Boolean = synchronized(pathChange) {
        synchronized(lock) {
            if (disposed || current !== expected.database || path != expected.path) return false
            current = null
            path = newPath
            true
        }
    }

    fun switchTo(newPath: Path) {
        currentPath()
        val old = synchronized(pathChange) {
            synchronized(lock) {
                val previous = current
                current = null
                path = newPath
                previous
            }
        }
        old?.close()
    }

    private fun resolveDefault(): Path {
        synchronized(lock) { firstDefault }?.let { return it }
        val resolved = defaultPath()
        return synchronized(lock) {
            val first = firstDefault ?: resolved.also { firstDefault = it }
            if (path == null) path = first
            first
        }
    }

    override fun dispose() {
        val old = synchronized(lock) {
            disposed = true
            current.also { current = null }
        }
        if (old != null) ApplicationManager.getApplication().executeOnPooledThread { closeAndLog(old) }
    }

    companion object {
        fun getInstance(): DatabaseService = service()
        internal fun closeAndLog(
            database: AutoCloseable,
            warn: (String, Throwable) -> Unit = { message, e -> logger<DatabaseService>().warn(message, e) },
        ) {
            try {
                database.close()
            } catch (e: Exception) {
                if (e is InterruptedException) Thread.currentThread().interrupt()
                warn("Closing the JNote database failed", e)
            }
        }
    }
}
