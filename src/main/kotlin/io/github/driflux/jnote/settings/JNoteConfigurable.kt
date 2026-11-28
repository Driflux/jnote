package io.github.driflux.jnote.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.driflux.jnote.JNoteBundle
import io.github.driflux.jnote.db.DatabasePaths
import java.nio.file.InvalidPathException
import java.util.concurrent.CompletableFuture

class JNoteConfigurable : BoundConfigurable(JNoteBundle.message("settings.displayName")) {
    internal var loadSettings: () -> Unit = { DbPathSettings.getInstance() }

    internal var loadStep: CompletableFuture<Void> = CompletableFuture.completedFuture(null)
        private set

    private var loaded = false
    private var generation = 0

    override fun createPanel(): DialogPanel = panel {
        loaded = false
        val current = ++generation
        row(JNoteBundle.message("settings.dbPath.label")) {
            val cell = textFieldWithBrowseButton(JNoteBundle.message("settings.dbPath.browse.title"))
                .align(AlignX.FILL)
                .enabled(false)
                .bindText(
                    { if (loaded) DatabasePaths.default().toString() else "" },
                    { text -> if (loaded) DbPathChanger.request(DatabasePaths.resolve(text)) },
                )
                .validationOnInput { field -> invalidMessage(field.text)?.let { error(it) } }
                .validationOnApply { field -> invalidMessage(field.text)?.let { error(it) } }
            loadStep = CompletableFuture.runAsync(loadSettings, AppExecutorUtil.getAppExecutorService())
                .thenRunAsync({
                    if (current != generation) return@thenRunAsync
                    loaded = true
                    cell.component.isEnabled = true
                    reset()
                }) { ApplicationManager.getApplication().invokeLater(it, ModalityState.any()) }
        }
    }

    override fun disposeUIResources() {
        generation++
        super.disposeUIResources()
    }

    private fun invalidMessage(text: String): String? = invalidReason(text)?.let { JNoteBundle.message(it.messageKey) }

    private fun invalidReason(text: String): DbPathChange.Reason? {
        val requested = try {
            DatabasePaths.resolve(text)
        } catch (_: InvalidPathException) {
            return DbPathChange.Reason.NOT_ABSOLUTE
        }
        return if (requested.isAbsolute) null else DbPathChange.Reason.NOT_ABSOLUTE
    }
}
