package io.github.driflux.jnote.db

import org.sqlite.JDBC
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ExecutionException

object DatabaseCopier {
    private const val CHUNK_SIZE = 1 shl 20

    fun copy(
        source: Path,
        target: Path,
        openDatabase: Database?,
        checkCancelled: () -> Unit,
        exclusive: (() -> Boolean) -> Boolean = { it() },
        commit: () -> Boolean,
    ): Boolean {
        if (openDatabase == null) {
            checkpointLeftoverWal(source)
            return copyFile(source, target, checkCancelled, exclusive, commit)
        }
        try {
            return openDatabase.submit { connection ->
                WalCheckpoint.truncateOrFail(connection)
                copyFile(source, target, checkCancelled, exclusive, commit).also { committed ->
                    if (committed) connection.createStatement().use { it.execute("PRAGMA query_only = ON") }
                }
            }.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun checkpointLeftoverWal(source: Path) {
        val wal = source.resolveSibling(source.fileName.toString() + "-wal")
        if (!Files.exists(source) || !Files.exists(wal) || Files.size(wal) == 0L) return
        val connection = JDBC().connect("jdbc:sqlite:$source", Properties())
            ?: error("sqlite-jdbc rejected url for $source")
        connection.use { WalCheckpoint.truncateOrFail(it) }
    }

    private fun copyFile(
        source: Path,
        target: Path,
        checkCancelled: () -> Unit,
        exclusive: (() -> Boolean) -> Boolean,
        commit: () -> Boolean,
    ): Boolean {
        requireNothingAt(target)
        if (!Files.exists(source)) {
            return exclusive {
                checkCancelled()
                requireNothingAt(target)
                commit()
            }
        }
        val parent = target.toAbsolutePath().parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, target.fileName.toString(), ".copying")
        try {
            Files.newInputStream(source).use { input ->
                Files.newOutputStream(temp).use { output ->
                    val buffer = ByteArray(CHUNK_SIZE)
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            checkCancelled()
            return exclusive { moveThenCommit(temp, target, checkCancelled, commit) }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun moveThenCommit(temp: Path, target: Path, checkCancelled: () -> Unit, commit: () -> Boolean): Boolean {
        checkCancelled()
        requireNothingAt(target)
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
        val committed = try {
            commit()
        } catch (e: Throwable) {
            Files.deleteIfExists(target)
            throw e
        }
        if (!committed) Files.deleteIfExists(target)
        return committed
    }

    private fun requireNothingAt(target: Path) {
        for (suffix in listOf("", "-wal", "-shm")) {
            val path = target.resolveSibling(target.fileName.toString() + suffix)
            if (Files.exists(path)) throw FileAlreadyExistsException(path.toString())
        }
    }
}
