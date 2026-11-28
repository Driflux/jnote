package io.github.driflux.jnote.gutter

import io.github.driflux.jnote.ui.Cancellable
import io.github.driflux.jnote.ui.DelayScheduler

internal interface PreviewHandle {
    val isOpen: Boolean

    fun close()
}

/** 한 줄을 덮는 노트(하나 이상)와 그 노트를 캐시에 채운 DB. 카드의 동작이 다른 DB에 묶이지 않도록 둘을 함께 넘긴다. */
internal class PreviewNotes(val database: io.github.driflux.jnote.db.Database, val notes: List<CachedNote>)

internal interface PreviewSource {
    fun notesAt(document: com.intellij.openapi.editor.Document, line: Int): PreviewNotes?

    object None : PreviewSource {
        override fun notesAt(document: com.intellij.openapi.editor.Document, line: Int): PreviewNotes? = null
    }
}

internal fun interface PreviewPresenter {
    fun show(preview: PreviewNotes, anchorY: Int, onEntered: () -> Unit, onExited: () -> Unit): PreviewHandle?
}

internal class GutterPreviewController(
    private val scheduler: DelayScheduler,
    private val notesAt: (Int) -> PreviewNotes?,
    private val presenter: PreviewPresenter,
    private val showDelayMs: Long = SHOW_DELAY_MS,
    private val closeDelayMs: Long = CLOSE_DELAY_MS,
) {
    private var line: Int? = null
    private var anchorY = 0
    private var handle: PreviewHandle? = null
    private var shownLine: Int? = null
    private var pendingShow: Cancellable? = null
    private var pendingClose: Cancellable? = null

    private var showToken = 0
    private var closeToken = 0

    internal val isShowing: Boolean get() = handle?.isOpen == true

    fun hover(line: Int?, anchorY: Int) {
        if (line == this.line) {
            if (line != null && line == shownLine) cancelClose()
            return
        }
        this.line = line
        this.anchorY = anchorY
        cancelShow()
        if (line != null && line == shownLine && handle?.isOpen == true) {
            cancelClose()
            return
        }
        scheduleClose()
        if (line != null && notesAt(line) != null) {
            val mine = ++showToken
            pendingShow = scheduler.schedule(showDelayMs) { if (mine == showToken) show() }
        }
    }

    fun dispose() {
        line = null
        cancelShow()
        cancelClose()
        closeNow()
    }

    private fun show() {
        pendingShow = null
        val target = line ?: return
        val preview = notesAt(target) ?: return
        cancelClose()
        closeNow()
        handle = presenter.show(preview, anchorY, onEntered = ::entered, onExited = ::scheduleClose)
        shownLine = target
    }

    private fun entered() {
        cancelShow()
        cancelClose()
    }

    private fun scheduleClose() {
        cancelClose()
        if (handle?.isOpen != true) return
        val mine = ++closeToken
        pendingClose = scheduler.schedule(closeDelayMs) { if (mine == closeToken) closeNow() }
    }

    private fun cancelClose() {
        closeToken++
        pendingClose?.cancel()
        pendingClose = null
    }

    private fun cancelShow() {
        showToken++
        pendingShow?.cancel()
        pendingShow = null
    }

    private fun closeNow() {
        pendingClose = null
        handle?.close()
        handle = null
        shownLine = null
    }

    companion object {
        const val SHOW_DELAY_MS = 400L

        const val CLOSE_DELAY_MS = 300L
    }
}
