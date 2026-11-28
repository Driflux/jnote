package io.github.driflux.jnote.ai

import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.driflux.jnote.JNoteBundle
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

class InboxReview(
    private val inbox: Inbox = Inbox(),
    private val start: (Project, List<ImportSource>, (ImportOutcome) -> Unit) -> Unit = { project, sources, done ->
        ImportFlow(project).start(sources, done)
    },
    private val background: Executor = AppExecutorUtil.getAppExecutorService(),
    private val recheck: (Project) -> Unit = { InboxCheck.getInstance().request(it) },
) {
    fun review(project: Project, files: List<InboxFile>) {
        val claims = files.map { AtomicReference<ClaimedFile?>() }
        val sources = files.mapIndexed { i, file ->
            ImportSource(file.path.fileName.toString()) {
                val claimed = inbox.claim(file) ?: error(JNoteBundle.message("import.problem.inboxTaken"))
                claims[i].set(claimed)
                Files.readString(claimed.path)
            }
        }
        start(project, sources) { outcome ->
            background.execute {
                claims.forEachIndexed { i, ref ->
                    val claimed = ref.get() ?: return@forEachIndexed
                    try {
                        val processed = outcome is ImportOutcome.Finished && i in outcome.decodedSources
                        if (processed) inbox.archive(claimed) else inbox.release(claimed)
                    } catch (e: Exception) {
                        thisLogger().warn("cannot move ${claimed.path}", e)
                    }
                }
                recheck(project)
            }
        }
    }
}
