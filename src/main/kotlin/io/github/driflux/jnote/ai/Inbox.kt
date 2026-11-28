package io.github.driflux.jnote.ai

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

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

    private fun describe(path: Path): InboxFile? = try {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (attributes.isRegularFile) InboxFile(path, attributes.size(), attributes.lastModifiedTime().toMillis()) else null
    } catch (_: IOException) {
        null
    }

    companion object {
        fun defaultDir(): Path = Paths.get(System.getProperty("user.home"), ".jnote", "inbox")
    }
}
