package io.github.driflux.jnote.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import io.github.driflux.jnote.NoteSelectRequested
import java.util.concurrent.atomic.AtomicReference

@Service(Service.Level.PROJECT)
internal class PendingNoteSelection {
    private val id = AtomicReference<Long?>()

    fun set(noteId: Long) = id.set(noteId)

    fun peek(): Long? = id.get()

    fun clear(noteId: Long) {
        id.updateAndGet { if (it == noteId) null else it }
    }

    fun take(): Long? = id.getAndSet(null)
}

internal object NoteSelection {
    private const val TOOL_WINDOW_ID = "JNote"

    fun request(project: Project, noteId: Long, openToolWindow: (Project) -> Unit = ::open) {
        project.service<PendingNoteSelection>().set(noteId)
        openToolWindow(project)
        ApplicationManager.getApplication().messageBus.syncPublisher(NoteSelectRequested.TOPIC).noteSelectRequested(project, noteId)
    }

    private fun open(project: Project) {
        ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null)
    }
}
