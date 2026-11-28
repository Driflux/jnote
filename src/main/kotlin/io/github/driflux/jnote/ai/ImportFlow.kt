package io.github.driflux.jnote.ai

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import io.github.driflux.jnote.JNoteBundle
import io.github.driflux.jnote.NotesChanged
import io.github.driflux.jnote.db.DatabaseService
import io.github.driflux.jnote.settings.DbPathNotifier
import java.util.concurrent.ExecutionException

class ImportFlow(
    private val project: Project,
    private val importer: () -> NoteImporter = { NoteImporter(DatabaseService.getInstance().database) },
    private val prepare: (List<ImportSource>, checkCanceled: () -> Unit) -> PreparedImport = ImportPreparation::prepare,
    private val askApproval: (Project, ImportPlan, List<ImportProblem>) -> Boolean = ImportPreviewDialog::ask,
    private val publish: () -> Unit = {
        ApplicationManager.getApplication().messageBus.syncPublisher(NotesChanged.TOPIC).notesChanged()
    },
) {
    fun start(sources: List<ImportSource>, onFinished: (ImportOutcome) -> Unit = {}) {
        PlanTask(Finish(onFinished), null) { checkCanceled -> prepare(sources, checkCanceled) }.queue()
    }

    private class Finish(private val callback: (ImportOutcome) -> Unit) {
        private var done = false

        operator fun invoke(outcome: ImportOutcome) {
            if (done) return
            done = true
            callback(outcome)
        }
    }

    private inner class PlanTask(
        private val finish: Finish,
        private val bound: NoteImporter?,
        private val prepare: (checkCanceled: () -> Unit) -> PreparedImport,
    ) : Task.Backgroundable(project, JNoteBundle.message("task.import.reading"), true) {
        @Volatile
        private var prepared: PreparedImport? = null

        @Volatile
        private var plan: ImportPlan? = null

        @Volatile
        private var target: NoteImporter? = null

        override fun run(indicator: ProgressIndicator) {
            val ready = prepare { indicator.checkCanceled() }
            indicator.checkCanceled()
            val chosen = bound ?: importer()
            plan = if (ready.notes.isEmpty()) ImportPlan(emptyList()) else unwrap { chosen.plan(ready.notes) { indicator.checkCanceled() }.get() }
            target = chosen
            prepared = ready
        }

        override fun onSuccess() {
            val ready = prepared
            val planned = plan
            val chosen = target
            if (project.isDisposed || ready == null || planned == null || chosen == null) return finish(ImportOutcome.NotApplied)
            try {
                decide(ready, planned, chosen)
            } catch (e: Throwable) {
                finish(ImportOutcome.NotApplied)
                throw e
            }
        }

        private fun decide(ready: PreparedImport, planned: ImportPlan, chosen: NoteImporter) {
            val problems = problems(ready, planned)
            when {
                planned.creates.isEmpty() && planned.updates.isEmpty() && ready.notes.isEmpty() && problems.isNotEmpty() -> {
                    notify("notification.import.failed.title", ImportMessages.problemList(problems), NotificationType.ERROR)
                    finish(
                        if (ready.decodedSources.isEmpty()) ImportOutcome.NotApplied
                        else ImportOutcome.Finished(ImportResult(0, 0, 0), ready.decodedSources),
                    )
                }
                planned.creates.isEmpty() && planned.updates.isEmpty() -> {
                    notify(
                        "notification.import.nothing.title",
                        join(JNoteBundle.message("notification.import.nothing.content"), ImportMessages.problemList(problems, planned.conflicts)),
                        if (problems.isEmpty() && planned.conflicts.isEmpty()) NotificationType.INFORMATION else NotificationType.WARNING,
                    )
                    finish(ImportOutcome.Finished(ImportResult(0, 0, planned.unchanged.size), ready.decodedSources))
                }
                askApproval(project, planned, problems) && !project.isDisposed -> ApplyTask(chosen, planned, ready, finish).queue()
                else -> finish(ImportOutcome.NotApplied)
            }
        }

        override fun onCancel() = finish(ImportOutcome.NotApplied)

        override fun onThrowable(error: Throwable) {
            failed(error)
            finish(ImportOutcome.NotApplied)
        }
    }

    private inner class ApplyTask(
        private val target: NoteImporter,
        private val plan: ImportPlan,
        private val prepared: PreparedImport,
        private val finish: Finish,
    ) : Task.Backgroundable(project, JNoteBundle.message("task.import.applying"), true) {
        @Volatile
        private var result: ImportResult? = null

        @Volatile
        private var outdated = false

        override fun run(indicator: ProgressIndicator) {
            try {
                result = unwrap { target.apply(plan) { indicator.checkCanceled() }.get() }
            } catch (_: PlanOutdatedException) {
                outdated = true
            }
        }

        override fun onCancel() = if (result != null) onSuccess() else finish(ImportOutcome.NotApplied)

        override fun onSuccess() {
            if (outdated) {
                if (project.isDisposed) return finish(ImportOutcome.NotApplied)
                try {
                    PlanTask(finish, target) { prepared }.queue()
                } catch (e: Throwable) {
                    finish(ImportOutcome.NotApplied)
                    throw e
                }
                return
            }
            val done = result ?: return finish(ImportOutcome.NotApplied)
            try {
                publish()
                if (!project.isDisposed) {
                    val problems = problems(prepared, plan)
                    val content = join(
                        JNoteBundle.message("notification.import.done.content", done.created, done.updated, done.unchanged),
                        ImportMessages.problemList(problems, plan.conflicts),
                    )
                    notify(
                        "notification.import.done.title",
                        content,
                        if (problems.isEmpty() && plan.conflicts.isEmpty()) NotificationType.INFORMATION else NotificationType.WARNING,
                    )
                }
            } finally {
                finish(ImportOutcome.Finished(done, prepared.decodedSources))
            }
        }

        override fun onThrowable(error: Throwable) {
            failed(error)
            finish(ImportOutcome.NotApplied)
        }
    }

    private fun problems(prepared: PreparedImport, plan: ImportPlan): List<ImportProblem> =
        prepared.problems + plan.skippedDuplicates.mapNotNull { it.uid }.distinct().map { ImportProblem.RepeatedUid(it) }

    private fun <T> unwrap(block: () -> T): T = try {
        block()
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }

    private fun failed(error: Throwable) {
        if (error is ProcessCanceledException) return
        val explained = when (error) {
            is BackupInTheWayException -> "notification.import.backupInTheWay.content" to error.path
            is BackupJournalInTheWayException -> "notification.import.backupJournal.content" to error.path
            else -> null
        }
        if (explained != null) {
            val (key, path) = explained
            notify("notification.import.failed.title", JNoteBundle.message(key, ImportMessages.escape(path.toString())), NotificationType.ERROR)
            return
        }
        val reason = ImportMessages.escape(error.message ?: error.javaClass.simpleName)
        notify("notification.import.failed.title", JNoteBundle.message("notification.import.failed.content", reason), NotificationType.ERROR)
    }

    private fun join(head: String, tail: String) = if (tail.isEmpty()) head else "$head<br>$tail"

    private fun notify(titleKey: String, content: String, type: NotificationType) {
        if (project.isDisposed) return
        NotificationGroupManager.getInstance().getNotificationGroup(DbPathNotifier.GROUP_ID)
            .createNotification(JNoteBundle.message(titleKey), content, type)
            .notify(project)
    }
}
