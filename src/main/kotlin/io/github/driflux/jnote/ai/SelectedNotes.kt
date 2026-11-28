package io.github.driflux.jnote.ai

import com.intellij.openapi.components.Service
import io.github.driflux.jnote.model.NoteSummary

/** 노트 목록에서 지금 선택된 노트. 목록이 갱신하고, 포커스가 에디터에 있어도 내보내기 액션이 읽는다. */
@Service(Service.Level.PROJECT)
class SelectedNotes {
    @Volatile
    var notes: List<NoteSummary> = emptyList()
}
