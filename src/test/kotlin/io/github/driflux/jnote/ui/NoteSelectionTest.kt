package io.github.driflux.jnote.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.driflux.jnote.NoteSelectRequested
import io.github.driflux.jnote.NoteSelectRequestedListener
import io.github.driflux.jnote.db.DatabasePaths
import io.github.driflux.jnote.db.DatabaseService
import io.github.driflux.jnote.db.NoteRepository
import io.github.driflux.jnote.model.NewNote
import io.github.driflux.jnote.model.Note
import io.github.driflux.jnote.project.ProjectKeyService
import java.nio.file.Files
import java.nio.file.Path

class NoteSelectionTest : BasePlatformTestCase() {
    private lateinit var dir: Path
    private val dbService get() = DatabaseService.getInstance()
    private val repo get() = NoteRepository(dbService.database)

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("jnote-selection").toRealPath()
        dbService.switchTo(dir.resolve("jnote.db"))
    }

    private val panels = mutableListOf<JNotePanel>()

    override fun tearDown() {
        try {
            try {
                panels.forEach { Disposer.dispose(it) }
                awaitUntil("pending loads drained") { panels.all { it.isIdle } }
                project.service<PendingNoteSelection>().take()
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

    private fun newPanel() = JNotePanel(project).also {
        panels += it
        Disposer.register(testRootDisposable, it)
    }

    private fun createThree(): List<Note> {
        val key = projectKey()
        return (1..3).map { repo.create(NewNote.code(key, "src/A.kt", it, it, "n$it")).get() }
    }

    fun testRequestSelectsTheNoteInAnOpenPanel() {
        val notes = createThree()
        val panel = newPanel()
        awaitUntil("list loaded") { panel.list.model.size == 3 }

        NoteSelection.request(project, notes[0].uid) { }

        awaitUntil("selected") { panel.list.selectedValue?.summary?.uid == notes[0].uid }
        assertNull(project.service<PendingNoteSelection>().peek())
    }

    fun testRequestMadeBeforeThePanelExistsIsAppliedAfterItsFirstLoad() {
        val notes = createThree()
        var opened = 0
        NoteSelection.request(project, notes[1].uid) { opened++ }
        assertEquals(1, opened)

        val panel = newPanel()

        awaitUntil("selected after first load") { panel.list.selectedValue?.summary?.uid == notes[1].uid }
        assertNull(project.service<PendingNoteSelection>().peek())
    }

    fun testRequestForANoteNotInTheListKeepsTheSelection() {
        val notes = createThree()
        val panel = newPanel()
        awaitUntil("list loaded") { panel.list.model.size == 3 }
        NoteSelection.request(project, notes[2].uid) { }
        awaitUntil("selected") { panel.list.selectedValue?.summary?.uid == notes[2].uid }

        NoteSelection.request(project, "missing") { }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals(notes[2].uid, panel.list.selectedValue?.summary?.uid)
    }

    fun testHandledRequestForAnIdOutsideTheLongCacheDoesNotComeBackOnReload() {
        val key = projectKey()
        val ids = (1..130).map { repo.create(NewNote.code(key, "src/A.kt", 1, 1, "n$it")).get() }.map { it.id to it.uid }
        val (target, targetUid) = ids.last()
        assertTrue(target >= 128)
        val panel = newPanel()
        awaitUntil("list loaded") { panel.list.model.size == ids.size }
        NoteSelection.request(project, targetUid) { }
        awaitUntil("selected") { panel.list.selectedValue?.summary?.id == target }
        assertNull(project.service<PendingNoteSelection>().peek())

        panel.list.selectedIndex = (0 until panel.list.model.size).first { panel.list.model.getElementAt(it).summary.id == ids[0].first }
        repo.create(NewNote.code(key, "src/B.kt", 1, 1, "added")).get()
        panel.reload()
        awaitUntil("reloaded") { panel.list.model.size == ids.size + 1 }

        assertEquals(ids[0].first, panel.list.selectedValue?.summary?.id)
    }

    fun testClearRemovesARequestHeldAsADifferentStringInstanceWithTheSameValue() {
        val pending = PendingNoteSelection()
        pending.set(String("uid-1".toCharArray()))

        pending.clear(String("uid-1".toCharArray()))

        assertNull(pending.peek())
    }

    fun testClearKeepsARequestWithAnotherUid() {
        val pending = PendingNoteSelection()
        pending.set("uid-2")

        pending.clear("uid-1")

        assertEquals("uid-2", pending.peek())
    }

    fun testRequestWaitingAcrossADatabaseSwitchDoesNotSelectANoteWithTheSameId() {
        val key = projectKey()
        val requested = repo.create(NewNote.code(key, "src/A.kt", 1, 1, "old database")).get()
        NoteSelection.request(project, requested.uid) { }
        dbService.switchTo(dir.resolve("other.db"))
        val sameId = repo.create(NewNote.code(key, "src/A.kt", 1, 1, "new database")).get()
        assertEquals(requested.id, sameId.id)
        assertFalse(requested.uid == sameId.uid)

        val panel = newPanel()
        awaitUntil("list loaded") { panel.list.model.size == 1 }

        assertNull(panel.list.selectedValue)
    }

    fun testRequestPublishesTheTopicWithProjectAndUid() {
        val received = mutableListOf<String>()
        ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(NoteSelectRequested.TOPIC, NoteSelectRequestedListener { p, uid -> if (p === project) received += uid })

        NoteSelection.request(project, "u-42") { }

        assertEquals(listOf("u-42"), received)
        project.service<PendingNoteSelection>().take()
    }
}
