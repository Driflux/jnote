package io.github.driflux.jnote.ai

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

data class ClaimedFile(val name: String, val path: Path)

data class InboxFile(val path: Path, val size: Long, val modified: Long)

class Inbox(val dir: Path = defaultDir()) {
    fun scan(): List<InboxFile> {
        if (!Files.isDirectory(dir)) return emptyList()
        val found = try {
            Files.newDirectoryStream(dir, "*.json").use { stream -> stream.mapNotNull(::describe) }
        } catch (_: NoSuchFileException) {
            emptyList()
        }
        return found.sortedBy { it.path.fileName.toString() }
    }

    fun claim(file: InboxFile): ClaimedFile? {
        val processing = Files.createDirectories(dir.resolve(PROCESSING))
        val name = file.path.fileName.toString()
        val target = processing.resolve(UUID.randomUUID().toString() + ".json")
        return try {
            Files.move(file.path, target, StandardCopyOption.ATOMIC_MOVE)
            ClaimedFile(name, target)
        } catch (_: NoSuchFileException) {
            null
        }
    }

    fun archive(claimed: ClaimedFile): Path = moveWithoutOverwrite(claimed, Files.createDirectories(dir.resolve(DONE)))

    fun release(claimed: ClaimedFile): Path = moveWithoutOverwrite(claimed, dir)

    private fun moveWithoutOverwrite(claimed: ClaimedFile, folder: Path): Path {
        val stem = claimed.name.removeSuffix(".json")
        for (n in 0 until MAX_NAME_TRIES) {
            val target = folder.resolve(if (n == 0) claimed.name else numbered(stem, n))
            try {
                try {
                    Files.createLink(target, claimed.path)
                    Files.delete(claimed.path)
                } catch (e: FileAlreadyExistsException) {
                    throw e
                } catch (_: UnsupportedOperationException) {
                    Files.move(claimed.path, target)
                } catch (_: FileSystemException) {
                    Files.move(claimed.path, target)
                }
                return target
            } catch (_: FileAlreadyExistsException) {
                continue
            }
        }
        throw IOException("no free name for ${claimed.name} in $folder")
    }

    private fun numbered(stem: String, n: Int): String {
        val suffix = "-$n.json"
        var head = stem
        while (head.isNotEmpty() && (head + suffix).toByteArray().size > MAX_NAME_BYTES) head = head.dropLast(1)
        if (head.isNotEmpty() && head.last().isHighSurrogate()) head = head.dropLast(1)
        return head + suffix
    }

    private fun describe(path: Path): InboxFile? = try {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (attributes.isRegularFile) InboxFile(path, attributes.size(), attributes.lastModifiedTime().toMillis()) else null
    } catch (_: IOException) {
        null
    }

    companion object {
        const val DONE = "done"
        const val PROCESSING = "processing"
        private const val MAX_NAME_TRIES = 1000
        private const val MAX_NAME_BYTES = 255

        fun defaultDir(): Path = Paths.get(System.getProperty("user.home"), ".jnote", "inbox")
    }
}
