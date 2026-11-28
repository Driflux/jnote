package io.github.driflux.jnote.gutter

import io.github.driflux.jnote.db.Database
import io.github.driflux.jnote.model.NoteStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

class FileNoteCacheTest {
    private val loads = mutableListOf<Pair<String, CompletableFuture<LoadedNotes>>>()
    private val changed = mutableListOf<String>()
    private val failed = mutableListOf<Throwable>()
    private val direct = Executor { it.run() }
    private val cache = FileNoteCache({ path -> CompletableFuture<LoadedNotes>().also { loads += path to it } }, direct)

    private fun CompletableFuture<LoadedNotes>.complete(notes: List<CachedNote>) = complete(LoadedNotes(null, notes))

    private fun note(id: Long, title: String = "t$id") = CachedNote(id, "u$id", title, "", emptyList(), null, NoteStatus.OK, 1, 1, "")

    private fun lookup(path: String, database: Database? = null) = cache.lookup(path, database, onChanged = { changed += path }, onFailed = { failed += it })?.notes

    @Test
    fun firstLookupStartsOneLoadAndReturnsNothingYet() {
        assertNull(lookup("a"))
        assertNull(lookup("a"))
        assertEquals(1, loads.size)
        assertFalse(cache.isIdle)
        assertEquals(emptyList<String>(), changed)
    }

    @Test
    fun afterTheLoadTheNotesAreServedWithoutAnotherLoadAndTheChangeIsReported() {
        lookup("a")
        val notes = listOf(note(1))
        loads.single().second.complete(notes)

        assertSame(notes, lookup("a"))
        assertSame(notes, lookup("a"))
        assertEquals(1, loads.size)
        assertEquals(listOf("a"), changed)
        assertTrue(cache.isIdle)
    }

    @Test
    fun peekGivesTheDatabaseOfTheLatestLoadEvenWhenTheNotesDidNotChange() {
        val first = Database(java.nio.file.Path.of("a.db"))
        val second = Database(java.nio.file.Path.of("b.db"))
        lookup("a", first)
        loads[0].second.complete(LoadedNotes(first, listOf(note(1))))
        cache.invalidate()
        lookup("a", first)

        loads[1].second.complete(LoadedNotes(second, listOf(note(1))))

        assertSame(second, cache.peek("a")!!.database)
        assertEquals(listOf(note(1)), cache.peek("a")!!.notes)
        assertEquals(listOf("a"), changed)
    }

    @Test
    fun anEntryReadFromAnotherDatabaseIsDroppedAndReadAgainFromTheCurrentOne() {
        val first = Database(java.nio.file.Path.of("a.db"))
        val second = Database(java.nio.file.Path.of("b.db"))
        lookup("a", first)
        loads[0].second.complete(LoadedNotes(first, listOf(note(1))))
        assertEquals(listOf(note(1)), lookup("a", first))
        assertEquals(1, loads.size)

        assertNull(lookup("a", second))
        assertEquals(2, loads.size)
        loads[1].second.complete(LoadedNotes(second, listOf(note(2))))

        assertEquals(listOf(note(2)), lookup("a", second))
        assertSame(second, cache.peek("a")!!.database)
    }

    @Test
    fun aLoadStillRunningForAnotherDatabaseCannotSettleTheReplacedEntry() {
        val first = Database(java.nio.file.Path.of("a.db"))
        val second = Database(java.nio.file.Path.of("b.db"))
        lookup("a", first)
        loads[0].second.complete(LoadedNotes(first, listOf(note(1))))
        cache.invalidate()
        lookup("a", first)

        assertNull(lookup("a", second))
        assertEquals(3, loads.size)
        loads[1].second.completeExceptionally(IllegalStateException("database is closed"))

        assertEquals(emptyList<Throwable>(), failed)
        loads[2].second.complete(LoadedNotes(second, emptyList()))
        assertEquals(emptyList<CachedNote>(), lookup("a", second))
        assertEquals("the empty result replacing another database's notes clears the old icons", listOf("a", "a"), changed)
    }

    @Test
    fun aFileWithoutNotesIsCachedAsEmptyWithoutAChangeAndNotLoadedAgain() {
        lookup("a")
        loads.single().second.complete(emptyList())

        assertEquals(emptyList<CachedNote>(), lookup("a"))
        assertEquals(emptyList<CachedNote>(), lookup("a"))
        assertEquals(1, loads.size)
        assertEquals(emptyList<String>(), changed)
    }

    @Test
    fun filesAreLoadedIndependently() {
        lookup("a")
        lookup("b")
        assertEquals(listOf("a", "b"), loads.map { it.first })
        loads[0].second.complete(listOf(note(1)))
        assertNull(lookup("b"))
        assertEquals(listOf(note(1)), lookup("a"))
        assertTrue(cache.contains("b"))
        assertFalse(cache.contains("c"))
    }

    @Test
    fun invalidateKeepsServingTheOldValueAndReloadsOnTheNextLookup() {
        lookup("a")
        loads[0].second.complete(listOf(note(1)))
        cache.invalidate()

        assertEquals(listOf(note(1)), lookup("a"))
        assertEquals(2, loads.size)
        // 읽는 동안 더 조회해도 다시 읽지 않는다
        assertEquals(listOf(note(1)), lookup("a"))
        assertEquals(2, loads.size)

        loads[1].second.complete(listOf(note(2)))
        assertEquals(listOf(note(2)), lookup("a"))
        assertEquals(listOf("a", "a"), changed)
    }

    @Test
    fun aReloadWithTheSameNotesIsNotReportedAsAChange() {
        lookup("a")
        loads[0].second.complete(listOf(note(1)))
        cache.invalidate()
        lookup("a")

        loads[1].second.complete(listOf(note(1)))

        assertEquals(listOf("a"), changed)
    }

    @Test
    fun clearDropsTheOldValueAndAnInFlightResultIsIgnored() {
        lookup("a")
        loads[0].second.complete(listOf(note(1)))
        cache.invalidate()
        lookup("a")
        cache.clear()

        assertNull(lookup("a"))
        val before = loads.size
        // clear 전에 시작한 읽기가 늦게 끝나도 새 항목을 덮거나 콜백을 부르지 않는다
        loads[1].second.complete(listOf(note(9)))
        assertEquals(before, loads.size)
        assertNull(lookup("a"))
        assertEquals(listOf("a"), changed)
    }

    @Test
    fun aResultThatWasInvalidatedWhileLoadingIsDroppedAndReloaded() {
        lookup("a")
        cache.invalidate()
        loads[0].second.complete(listOf(note(1)))

        assertEquals(2, loads.size)
        assertEquals(emptyList<String>(), changed)
        assertNull(lookup("a"))

        loads[1].second.complete(listOf(note(2)))
        assertEquals(listOf(note(2)), lookup("a"))
        assertEquals(listOf("a"), changed)
    }

    @Test
    fun aFailedLoadIsReportedOnceAndNotRetriedUntilInvalidated() {
        lookup("a")
        val error = IllegalStateException("db locked")
        loads[0].second.completeExceptionally(error)

        assertNull(lookup("a"))
        assertNull(lookup("a"))
        assertEquals(1, loads.size)
        assertEquals(listOf<Throwable>(error), failed)
        assertTrue(cache.isIdle)

        cache.invalidate()
        assertNull(lookup("a"))
        loads[1].second.complete(listOf(note(1)))
        assertEquals(listOf(note(1)), lookup("a"))
    }

    @Test
    fun aFailedReloadKeepsServingTheLastValue() {
        lookup("a")
        loads[0].second.complete(listOf(note(1)))
        cache.invalidate()
        lookup("a")

        loads[1].second.completeExceptionally(IllegalStateException("db locked"))

        assertEquals(listOf(note(1)), lookup("a"))
        assertEquals(1, failed.size)
    }

    @Test
    fun aLoaderThatThrowsIsReportedAsAFailedLoad() {
        val throwing = FileNoteCache({ error("boom") }, direct)
        assertNull(throwing.lookup("a", null, onChanged = { }, onFailed = { failed += it }))
        assertNull(throwing.lookup("a", null, onChanged = { }, onFailed = { failed += it }))
        assertEquals(listOf("boom"), failed.map { it.message })
    }

    @Test
    fun overTheFileLimitTheCacheStartsOver() {
        val small = FileNoteCache({ path -> CompletableFuture<LoadedNotes>().also { loads += path to it } }, direct, maxFiles = 2)
        small.lookup("a", null, { }, { })
        small.lookup("b", null, { }, { })
        loads[0].second.complete(listOf(note(1)))
        small.lookup("c", null, { }, { })

        assertNull(small.lookup("a", null, { }, { }))
        assertEquals(4, loads.size)
    }
}
