package io.github.driflux.jnote.gutter

import io.github.driflux.jnote.model.Note
import io.github.driflux.jnote.model.NoteStatus
import io.github.driflux.jnote.model.Tag

data class CachedNote(
    val id: Long,
    val uid: String,
    val title: String,
    val bodyPreview: String,
    val tags: List<String>,
    val aiSource: String?,
    val status: NoteStatus,
    val startLine: Int,
    val endLine: Int,
    val snippetHead: String,
) {
    companion object {
        const val SNIPPET_LINES = 5

        const val SNIPPET_MAX_CHARS = 600

        fun of(note: Note, tags: List<Tag>): CachedNote? {
            val start = note.startLine ?: return null
            val end = note.endLine ?: return null
            return CachedNote(
                id = note.id,
                uid = note.uid,
                title = note.title,
                bodyPreview = NotePreviewText.body(note.body),
                tags = tags.map { it.name },
                aiSource = note.aiSource,
                status = note.status,
                startLine = start,
                endLine = end,
                snippetHead = snippetHead(note.snapshot),
            )
        }

        internal fun snippetHead(snapshot: String?): String =
            snapshot?.lineSequence()?.take(SNIPPET_LINES)?.joinToString("\n")?.take(SNIPPET_MAX_CHARS).orEmpty()
    }
}

data class LineGroup(val line: Int, val notes: List<CachedNote>) {
    val approxOnly: Boolean get() = notes.all { it.status == NoteStatus.APPROX }
}

object GutterLines {
    fun group(notes: List<CachedNote>): List<LineGroup> =
        notes.filter { it.status == NoteStatus.OK || it.status == NoteStatus.APPROX }
            .groupBy { it.startLine }
            .toSortedMap()
            .map { (line, same) -> LineGroup(line, same.sortedBy { it.id }) }
}
