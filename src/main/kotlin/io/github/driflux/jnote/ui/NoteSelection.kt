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
    private val uid = AtomicReference<String?>()

    fun set(noteUid: String) = uid.set(noteUid)

    fun peek(): String? = uid.get()

    fun clear(noteUid: String) {
        uid.updateAndGet { if (it == noteUid) null else it }
    }

    fun take(): String? = uid.getAndSet(null)
}

internal object NoteSelection {
    private const val TOOL_WINDOW_ID = "JNote"

    fun request(project: Project, uid: String, openToolWindow: (Project) -> Unit = ::open) {
        project.service<PendingNoteSelection>().set(uid)
        openToolWindow(project)
        ApplicationManager.getApplication().messageBus.syncPublisher(NoteSelectRequested.TOPIC).noteSelectRequested(project, uid)
    }

    private fun open(project: Project) {
        ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null)
    }
}
