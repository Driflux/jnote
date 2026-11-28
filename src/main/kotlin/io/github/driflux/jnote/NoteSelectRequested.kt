package io.github.driflux.jnote

import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

fun interface NoteSelectRequestedListener {
    fun noteSelectRequested(project: Project, uid: String)
}

object NoteSelectRequested {
    @JvmField
    val TOPIC: Topic<NoteSelectRequestedListener> =
        Topic.create("JNote note select requested", NoteSelectRequestedListener::class.java)
}
