package io.github.driflux.jnote.ai

import com.intellij.openapi.components.Service
import io.github.driflux.jnote.model.NoteSummary

@Service(Service.Level.PROJECT)
class SelectedNotes {
    @Volatile
    var notes: List<NoteSummary> = emptyList()
}
