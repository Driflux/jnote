package io.github.driflux.jnote.ui

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.driflux.jnote.JNoteBundle
import io.github.driflux.jnote.db.DatabasePaths
import io.github.driflux.jnote.db.DatabaseService
import io.github.driflux.jnote.db.NoteRepository
import io.github.driflux.jnote.db.TagRepository
import io.github.driflux.jnote.model.NewNote
import io.github.driflux.jnote.model.Note
import io.github.driflux.jnote.project.ProjectKeyService
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.KeyStroke

class ToolWindowKeyboardTest : BasePlatformTestCase() {
    private lateinit var dir: Path
    private val dbService get() = DatabaseService.getInstance()
    private val repo get() = NoteRepository(dbService.database)
    private val opened = mutableListOf<Note>()
    private val panels = mutableListOf<JNotePanel>()

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("jnote-keys").toRealPath()
        dbService.switchTo(dir.resolve("jnote.db"))
    }

    override fun tearDown() {
        try {
            try {
                panels.forEach { Disposer.dispose(it) }
                awaitUntil("pending loads drained") { panels.all { it.isIdle } }
            } finally {
                dbService.switchTo(DatabasePaths.default())
                dir.toFile().deleteRecursively()
            }
        } finally {
            super.tearDown()
        }
    }

    private fun projectKey(): String =
        ApplicationManager.getApplication().executeOnPooledThread<String> { project.service<ProjectKeyService>().resolve().key }.get()

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out: $message" }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun recordGoTo(target: Project, note: Note) {
        check(target === project)
        opened += note
    }

    private fun newPanel(): JNotePanel = JNotePanel(project, AppDelayScheduler, goToCode = ::recordGoTo).also {
        panels += it
        Disposer.register(testRootDisposable, it)
    }

    private fun showNote(panel: JNotePanel, title: String) {
        awaitUntil("listed") { (0 until panel.list.model.size).any { panel.list.model.getElementAt(it).title == title } }
        panel.list.selectedIndex = (0 until panel.list.model.size).first { panel.list.model.getElementAt(it).title == title }
        awaitUntil("detail shown") { panel.detail.isVisible && panel.detail.titleLabel.text == title }
    }
    private fun press(panel: JNotePanel, keyCode: Int) {
        val name = panel.list.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStroke(keyCode, 0))
        assertNotNull("no binding for key $keyCode", name)
        panel.list.actionMap.get(name).actionPerformed(ActionEvent(panel.list, ActionEvent.ACTION_PERFORMED, ""))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun clipboard(): String? = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)

    fun testCopySnippetPutsTheSnapshotOnTheClipboard() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 2, "with snippet", snapshot = "val a = 1\nval b = 2")).get()
        val panel = newPanel()
        showNote(panel, "with snippet")
        assertTrue(panel.detail.copySnippetButton.isVisible)

        panel.detail.copySnippetButton.doClick(0)

        assertEquals("val a = 1\nval b = 2", clipboard())
    }

    fun testCopySnippetIsHiddenWhenTheNoteHasNoSnippet() {
        repo.create(NewNote.free("free")).get()
        val panel = newPanel()
        showNote(panel, "free")
        assertFalse(panel.detail.copySnippetButton.isVisible)
    }

    fun testFindShortcutFocusesAndSelectsTheSearchText() {
        val panel = newPanel()
        panel.searchField.text = "abc"
        assertTrue(panel.focusSearchAction.shortcutSet.shortcuts.toList() == CommonShortcuts.getFind().shortcuts.toList())

        panel.focusSearchAction.actionPerformed(TestActionEvent.createTestEvent(panel.focusSearchAction))

        assertEquals("abc", panel.searchField.textEditor.selectedText)
    }

    fun testEnterOnAListedCodeNoteGoesToItsCode() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 3, 4, "code note")).get()
        val panel = newPanel()
        showNote(panel, "code note")

        press(panel, KeyEvent.VK_ENTER)

        assertEquals(listOf("code note"), opened.map { it.title })
    }

    fun testEnterOnAFreeNoteDoesNothing() {
        repo.create(NewNote.free("free")).get()
        val panel = newPanel()
        showNote(panel, "free")

        press(panel, KeyEvent.VK_ENTER)

        assertTrue(opened.isEmpty())
    }

    fun testKeysDoNothingWhileTheNewSelectionIsStillLoading() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "a")).get()
        val b = repo.create(NewNote.code(projectKey(), "src/B.kt", 1, 1, "b")).get()
        val panel = newPanel()
        showNote(panel, "a")
        val release = java.util.concurrent.CountDownLatch(1)
        dbService.database.submit { release.await(10, java.util.concurrent.TimeUnit.SECONDS) }

        panel.list.selectedIndex = (0 until panel.list.model.size).first { panel.list.model.getElementAt(it).summary.id == b.id }
        press(panel, KeyEvent.VK_ENTER)
        press(panel, KeyEvent.VK_DELETE)
        release.countDown()

        assertTrue("the old note's detail must not act", opened.isEmpty())
        awaitUntil("b shown") { panel.detail.isVisible && panel.detail.titleLabel.text == "b" }
        assertEquals(2, repo.list(projectKey(), false).get().size)
    }

    fun testKeysDoNothingWhileTheSelectionIsStillBeingDragged() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "a")).get()
        val b = repo.create(NewNote.code(projectKey(), "src/B.kt", 1, 1, "b")).get()
        val panel = newPanel()
        showNote(panel, "a")

        panel.list.valueIsAdjusting = true
        panel.list.selectedIndex = (0 until panel.list.model.size).first { panel.list.model.getElementAt(it).summary.id == b.id }
        press(panel, KeyEvent.VK_ENTER)
        press(panel, KeyEvent.VK_DELETE)

        assertTrue(opened.isEmpty())
        assertEquals(2, repo.list(projectKey(), false).get().size)
    }

    fun testDeleteWithSeveralNotesSelectedDeletesThemAllWithOneUndo() {
        val shown = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                shown += notification
            }
        })
        val a = repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "a")).get()
        repo.create(NewNote.code(projectKey(), "src/B.kt", 1, 1, "keep")).get()
        val c = repo.create(NewNote.free("c")).get()
        val panel = newPanel()
        awaitUntil("listed") { panel.list.model.size == 3 }
        panel.list.selectedIndices = (0 until panel.list.model.size).filter { panel.list.model.getElementAt(it).title != "keep" }.toIntArray()

        press(panel, KeyEvent.VK_DELETE)

        awaitUntil("both deleted") { repo.get(a.id).get() == null && repo.get(c.id).get() == null }
        awaitUntil("list refreshed") { (0 until panel.list.model.size).map { panel.list.model.getElementAt(it).title } == listOf("keep") }
        val notification = shown.single()
        assertEquals(JNoteBundle.message("toolWindow.notification.deletedMany", 2), notification.content)
        val undo = notification.actions.single() as NotificationAction

        undo.actionPerformed(TestActionEvent.createTestEvent(undo), notification)

        awaitUntil("both restored") { repo.get(a.id).get() == a && repo.get(c.id).get() == c }
    }

    fun testUndoRestoresEveryNoteAndTagWhenANoteCreatedMeanwhileTookADeletedId() {
        val shown = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                shown += notification
            }
        })
        val tags = TagRepository(dbService.database)
        val a = repo.create(NewNote.free("a")).get()
        repo.create(NewNote.free("keep")).get()
        val c = repo.create(NewNote.free("c"), listOf("x")).get()
        val panel = newPanel()
        awaitUntil("listed") { panel.list.model.size == 3 }
        panel.list.selectedIndices = (0 until panel.list.model.size).filter { panel.list.model.getElementAt(it).title != "keep" }.toIntArray()

        press(panel, KeyEvent.VK_DELETE)

        awaitUntil("undo offered") { shown.isNotEmpty() }
        val undo = shown.single().actions.single() as NotificationAction
        val created = repo.create(NewNote.free("created meanwhile")).get()
        assertEquals("SQLite gives the next note the deleted highest id", c.id, created.id)

        undo.actionPerformed(TestActionEvent.createTestEvent(undo), shown.single())

        awaitUntil("all listed") { (0 until panel.list.model.size).map { panel.list.model.getElementAt(it).title }.sorted() == listOf("a", "c", "created meanwhile", "keep") }
        assertEquals(a, repo.get(a.id).get())
        val restoredC = requireNotNull(repo.getByUid(c.uid).get())
        assertEquals(c.copy(id = restoredC.id), restoredC)
        assertEquals(listOf("x"), tags.tagsOf(restoredC.id).get().map { it.name })
        assertEquals(created, repo.get(created.id).get())
        assertEquals("no restore failure was reported", 1, shown.size)
    }

    fun testDeleteWhileTheShownRowIsStillBeingDraggedDoesNothing() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "a")).get()
        repo.create(NewNote.free("b")).get()
        val panel = newPanel()
        showNote(panel, "a")

        panel.list.valueIsAdjusting = true
        press(panel, KeyEvent.VK_DELETE)

        assertEquals(2, repo.list(projectKey(), false).get().size)
    }

    fun testDeleteWhileSeveralRowsAreStillBeingDraggedDoesNothing() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "a")).get()
        repo.create(NewNote.free("b")).get()
        val panel = newPanel()
        awaitUntil("listed") { panel.list.model.size == 2 }

        panel.list.valueIsAdjusting = true
        panel.list.selectedIndices = intArrayOf(0, 1)
        press(panel, KeyEvent.VK_DELETE)

        assertEquals(2, repo.list(projectKey(), false).get().size)
    }

    fun testDeleteRemovesTheSelectedNoteAndTheListFollows() {
        repo.create(NewNote.code(projectKey(), "src/A.kt", 1, 1, "keep")).get()
        val gone = repo.create(NewNote.code(projectKey(), "src/B.kt", 1, 1, "gone")).get()
        val panel = newPanel()
        showNote(panel, "gone")

        press(panel, KeyEvent.VK_DELETE)

        awaitUntil("note deleted") { repo.get(gone.id).get() == null }
        awaitUntil("list refreshed") { (0 until panel.list.model.size).map { panel.list.model.getElementAt(it).title } == listOf("keep") }
    }
}
