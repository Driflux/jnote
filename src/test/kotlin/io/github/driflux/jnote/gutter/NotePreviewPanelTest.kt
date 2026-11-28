package io.github.driflux.jnote.gutter

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import io.github.driflux.jnote.model.NoteStatus
import java.awt.Component
import java.awt.Container

class NotePreviewPanelTest : BasePlatformTestCase() {
    private val calls = mutableListOf<String>()
    private val actions = object : PreviewActions {
        override fun edit(noteId: Long, uid: String) { calls += "edit $noteId $uid" }

        override fun open(noteId: Long, uid: String) { calls += "open $noteId $uid" }

        override fun delete(noteId: Long, uid: String) { calls += "delete $noteId $uid" }
    }

    private fun note(id: Long, title: String = "title $id", body: String = "body $id", tags: List<String> = listOf("a", "b"), ai: String? = null, snippet: String = "code $id") =
        CachedNote(id, "u$id", title, body, tags, ai, NoteStatus.OK, 1, 3, snippet)

    private fun all(root: Component): List<Component> =
        listOf(root) + ((root as? Container)?.components?.flatMap { all(it) } ?: emptyList())

    private inline fun <reified T : Component> find(root: Component, name: String): T? = all(root).filterIsInstance<T>().firstOrNull { it.name == name }

    private fun labels(root: Component) = all(root).filterIsInstance<JBLabel>().map { it.text }

    fun testACardShowsTitleTagsBodySnippetAndTheThreeActions() {
        val panel = NotePreviewPanel.build(listOf(note(1)), actions)

        assertTrue(labels(panel).contains("title 1"))
        assertEquals("#a #b", find<JBLabel>(panel, "tags")!!.text)
        assertEquals("body 1", find<JBTextArea>(panel, "body")!!.text)
        assertEquals("code 1", find<JBTextArea>(panel, "snippet")!!.text)
        assertNotNull(find<ActionLink>(panel, "edit"))
        assertNotNull(find<ActionLink>(panel, "open"))
        assertNotNull(find<ActionLink>(panel, "delete"))
    }

    fun testAnEmptyBodyPreviewShowsNoBodyArea() {
        assertNull(find<JBTextArea>(NotePreviewPanel.build(listOf(note(1, body = "")), actions), "body"))
    }

    fun testTheAiBadgeAppearsOnlyForNotesWithAnAiSource() {
        assertNotNull(find<JBLabel>(NotePreviewPanel.build(listOf(note(1, ai = "Claude")), actions), "aiBadge"))
        assertNull(find<JBLabel>(NotePreviewPanel.build(listOf(note(2)), actions), "aiBadge"))
        assertNull(find<JBLabel>(NotePreviewPanel.build(listOf(note(3, ai = "  ")), actions), "aiBadge"))
    }

    fun testImportedHtmlIsNeverParsedIntoAnHtmlView() {
        val label = NotePreviewPanel.plainLabel("<html><img src=\"file:///x.png\"><b>x</b>")

        assertNull(label.getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey))
        assertEquals("<html><img src=\"file:///x.png\"><b>x</b>", label.text)
    }

    fun testALongBodyLineGetsHeightForItsWrappedLines() {
        val short = NotePreviewPanel.build(listOf(note(1, body = "short")), actions)
        val long = NotePreviewPanel.build(listOf(note(2, body = "word ".repeat(90).trim())), actions)

        assertTrue(long.preferredSize.height > short.preferredSize.height + 40)
    }

    fun testEmptyPartsAreLeftOut() {
        val panel = NotePreviewPanel.build(listOf(note(1, body = "", tags = emptyList(), snippet = "")), actions)

        assertNull(find<JBLabel>(panel, "tags"))
        assertNull(find<JBTextArea>(panel, "body"))
        assertNull(find<JBTextArea>(panel, "snippet"))
    }

    fun testTheActionLinksCallBackWithTheirNoteIdAndUid() {
        val panel = NotePreviewPanel.build(listOf(note(7)), actions)

        for (name in listOf("edit", "open", "delete")) find<ActionLink>(panel, name)!!.doClick()

        assertEquals(listOf("edit 7 u7", "open 7 u7", "delete 7 u7"), calls)
    }

    fun testOnlyTheFirstThreeCardsShowAndTheRestAreCounted() {
        val panel = NotePreviewPanel.build((1L..5L).map { note(it) }, actions)

        assertEquals(3, all(panel).filterIsInstance<ActionLink>().count { it.name == "edit" })
        assertTrue(labels(panel).any { it.contains("2 more notes") })
    }

    fun testNoteTextIsShownAsPlainTextNotHtml() {
        val panel = NotePreviewPanel.build(listOf(note(1, title = "<html><b>x</b>", tags = listOf("<html>t"), body = "<script>")), actions)

        assertEquals(true, find<JBLabel>(panel, "title")!!.getClientProperty("html.disable"))
        assertEquals(true, find<JBLabel>(panel, "tags")!!.getClientProperty("html.disable"))
        assertTrue(labels(panel).contains("<html><b>x</b>"))
        assertEquals("<script>", find<JBTextArea>(panel, "body")!!.text)
    }

    fun testThePopupOpensWithoutTakingFocusAndClosesThroughItsHandle() {
        myFixture.configureByText("PreviewPopup.txt", "a\nb\nc")
        val editor = myFixture.editor as com.intellij.openapi.editor.ex.EditorEx
        var entered = 0
        val database = io.github.driflux.jnote.db.Database(java.nio.file.Path.of("preview.db"))
        val boundTo = mutableListOf<io.github.driflux.jnote.db.Database>()
        val handle = NotePreviewPopup(editor) { boundTo += it; actions }.show(PreviewNotes(database, listOf(note(1))), 10, { entered++ }, {})

        assertNotNull(handle)
        assertSame("the actions are bound to the database the cards came from", database, boundTo.single())
        assertTrue(handle!!.isOpen)
        handle.close()
        assertFalse(handle.isOpen)
    }
}
