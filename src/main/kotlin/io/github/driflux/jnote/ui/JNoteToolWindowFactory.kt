package io.github.driflux.jnote.ui

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.ui.content.ContentFactory
import io.github.driflux.jnote.action.NewFreeNoteAction
import io.github.driflux.jnote.ai.InboxCheck

class JNoteToolWindowFactory(
    private val checkInbox: (Project) -> Unit = { InboxCheck.getInstance().request(it) },
) : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = JNotePanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        toolWindow.setTitleActions(listOf(ActionManager.getInstance().getAction(NewFreeNoteAction.ID)))
        project.messageBus.connect(panel).subscribe(ToolWindowManagerListener.TOPIC, activationListener(project, toolWindow.id))
        checkInbox(project)
    }

    internal fun activationListener(project: Project, id: String) = object : ToolWindowManagerListener {
        override fun stateChanged(
            toolWindowManager: ToolWindowManager,
            toolWindow: ToolWindow,
            changeType: ToolWindowManagerListener.ToolWindowManagerEventType,
        ) {
            if (toolWindow.id == id && changeType == ToolWindowManagerListener.ToolWindowManagerEventType.ActivateToolWindow) checkInbox(project)
        }
    }
}
