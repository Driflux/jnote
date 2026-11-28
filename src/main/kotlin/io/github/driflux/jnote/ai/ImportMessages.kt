package io.github.driflux.jnote.ai

import io.github.driflux.jnote.JNoteBundle

internal object ImportMessages {
    private const val MAX_PROBLEMS = 10

    fun summary(plan: ImportPlan, skipped: Int): String =
        JNoteBundle.message("dialog.importPreview.summary", plan.creates.size, plan.updates.size, plan.unchanged.size, skipped + plan.conflicts.size)

    fun rows(plan: ImportPlan): List<String> =
        plan.creates.map { JNoteBundle.message("dialog.importPreview.row.new", it.note.title) } +
            plan.updates.map { update ->
                val key = when {
                    update.emptiedBody && update.emptiedTags -> "dialog.importPreview.row.updated.clearsBoth"
                    update.emptiedBody -> "dialog.importPreview.row.updated.clearsBody"
                    update.emptiedTags -> "dialog.importPreview.row.updated.clearsTags"
                    else -> "dialog.importPreview.row.updated"
                }
                JNoteBundle.message(key, update.note.title)
            } +
            plan.conflicts.map { conflict ->
                val key = if (conflict.current == null) "dialog.importPreview.row.conflict.deleted" else "dialog.importPreview.row.conflict.changed"
                JNoteBundle.message(key, conflict.note.title)
            }

    fun describe(problem: ImportProblem): String = when (problem) {
        is ImportProblem.Unreadable -> JNoteBundle.message("import.problem.unreadable", problem.document, problem.reason)
        is ImportProblem.Rejected -> JNoteBundle.message("import.document.${problem.error.name}", problem.document)
        is ImportProblem.Skipped -> {
            val reason = JNoteBundle.message("import.problem.${problem.item.problem.name}")
            val uid = problem.item.uid
            if (uid == null) {
                JNoteBundle.message("import.problem.item", problem.document, problem.item.index + 1, problem.item.field, reason)
            } else {
                JNoteBundle.message("import.problem.itemWithUid", problem.document, problem.item.index + 1, uid, problem.item.field, reason)
            }
        }
        is ImportProblem.DuplicateAcrossDocuments -> JNoteBundle.message("import.problem.sharedUid", problem.uid, problem.document)
        is ImportProblem.RepeatedUid -> JNoteBundle.message("import.problem.repeatedUid", problem.uid)
    }

    fun describe(conflict: PlannedItem.Conflict): String {
        val key = if (conflict.current == null) "import.problem.conflict.deleted" else "import.problem.conflict.changed"
        return JNoteBundle.message(key, conflict.note.uid!!, conflict.note.title)
    }

    fun problemList(problems: List<ImportProblem>, conflicts: List<PlannedItem.Conflict> = emptyList()): String {
        val total = problems.size + conflicts.size
        if (total == 0) return ""
        val shown = (problems.asSequence().map(::describe) + conflicts.asSequence().map(::describe)).take(MAX_PROBLEMS).map(::escape).toList()
        val more = total - shown.size
        val lines = listOf(JNoteBundle.message("notification.import.skipped", total)) + shown +
            (if (more > 0) listOf(JNoteBundle.message("notification.import.skipped.more", more)) else emptyList())
        return lines.joinToString("<br>")
    }

    fun escape(text: String): String = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text)
}
