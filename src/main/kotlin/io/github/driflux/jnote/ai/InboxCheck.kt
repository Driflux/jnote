package io.github.driflux.jnote.ai

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.driflux.jnote.JNoteBundle
import io.github.driflux.jnote.settings.DbPathNotifier
import java.util.concurrent.Executor

@Service(Service.Level.APP)
class InboxCheck internal constructor(
    private val inbox: () -> Inbox,
    private val background: Executor,
    private val ui: Executor,
    private val present: (Project, List<InboxFile>) -> Notification,
) {
    constructor() : this(
        { Inbox() },
        AppExecutorUtil.getAppExecutorService(),
        Executor { ApplicationManager.getApplication().invokeLater(it, ModalityState.nonModal()) },
        ::notifyWaiting,
    )

    private class Shown(val files: List<InboxFile>, val notification: Notification)

    private val lock = Any()
    private var scanning = false
    private val rescanFor = LinkedHashSet<Project>()

    private val shown = HashMap<Project, Shown>()
    private val watching = HashSet<Project>()

    fun request(project: Project) {
        synchronized(lock) {
            if (scanning) {
                rescanFor.add(project)
                return
            }
            scanning = true
        }
        scan(project)
    }

    private fun scan(project: Project) {
        try {
            background.execute {
                val files = try {
                    inbox().scan()
                } catch (e: Exception) {
                    thisLogger().warn("inbox scan failed", e)
                    null
                }
                ui.execute {
                    try {
                        if (files != null) update(project, files)
                    } finally {
                        next()?.let(::scan)
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(lock) {
                scanning = false
                rescanFor.clear()
            }
            throw e
        }
    }

    private fun next(): Project? = synchronized(lock) {
        rescanFor.firstOrNull().also {
            if (it == null) scanning = false else rescanFor.remove(it)
        }
    }

    private fun update(project: Project, files: List<InboxFile>) {
        shown.keys.removeIf { it.isDisposed }
        val current = shown[project]
        if (files.isEmpty()) {
            current?.notification?.expire()
            shown.remove(project)
            return
        }
        if (project.isDisposed) return
        current?.notification?.expire()
        shown[project] = Shown(files, present(project, files))
        if (watching.add(project)) {
            Disposer.register(project) {
                watching.remove(project)
                shown.remove(project)?.notification?.expire()
            }
        }
    }

    companion object {
        fun getInstance(): InboxCheck = service()

        private fun notifyWaiting(project: Project, files: List<InboxFile>): Notification =
            NotificationGroupManager.getInstance().getNotificationGroup(DbPathNotifier.GROUP_ID)
                .createNotification(
                    JNoteBundle.message("notification.inbox.waiting.title"),
                    JNoteBundle.message("notification.inbox.waiting.content", files.size),
                    NotificationType.INFORMATION,
                )
                .addAction(
                    NotificationAction.createSimpleExpiring(JNoteBundle.message("notification.inbox.review")) {
                        InboxReview().review(project, files)
                    },
                )
                .also { it.notify(project) }
    }
}
