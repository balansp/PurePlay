package com.pureplay.player.domain.shuffle

import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShuffleEngineTest {

    /** 3 folders × 3 tracks: A1 A2 A3 B1 B2 B3 C1 C2 C3. */
    private val items = listOf("A", "B", "C").flatMap { f -> (1..3).map { SequenceItem("$f$it", f) } }
    private val ids = items.map { it.id }

    private fun engine(seed: Int = 42) = ShuffleEngine(Random(seed))

    /** Plays the entire cycle from the current track, returning the heard order. */
    private fun ShuffleEngine.drain(repeat: RepeatMode = RepeatMode.OFF): List<String> {
        val heard = mutableListOf(currentId!!)
        while (true) heard += next(repeat, automatic = true) ?: break
        return heard
    }

    @Test
    fun `mode cycle order is all, folders, within folders, off`() {
        assertEquals(ShuffleMode.SHUFFLE_FOLDERS, ShuffleMode.SHUFFLE_ALL_SONGS.next())
        assertEquals(ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS, ShuffleMode.SHUFFLE_FOLDERS.next())
        assertEquals(ShuffleMode.SHUFFLE_OFF, ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS.next())
        assertEquals(ShuffleMode.SHUFFLE_ALL_SONGS, ShuffleMode.SHUFFLE_OFF.next())
    }

    @Test
    fun `shuffle off preserves folder and song order`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF)
        assertEquals(ids, e.drain())
    }

    @Test
    fun `shuffle all songs plays every track exactly once in a random order`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
        val heard = e.drain()
        assertEquals(ids.toSet(), heard.toSet())
        assertEquals(ids.size, heard.size)
        assertNotEquals(ids, heard)
    }

    @Test
    fun `shuffle all is deterministic for a seed`() {
        val a = engine(7).apply { reset(items, ShuffleMode.SHUFFLE_ALL_SONGS) }.drain()
        val b = engine(7).apply { reset(items, ShuffleMode.SHUFFLE_ALL_SONGS) }.drain()
        assertEquals(a, b)
    }

    @Test
    fun `shuffle folders randomises folder order but keeps song order inside folders`() {
        val orders = (1..20).map { seed ->
            engine(seed).apply { reset(items, ShuffleMode.SHUFFLE_FOLDERS) }.drain()
        }
        orders.forEach { heard ->
            assertEquals(9, heard.size)
            heard.chunked(3).forEach { group ->
                val folder = group.first().first()
                assertEquals(listOf("${folder}1", "${folder}2", "${folder}3"), group)
            }
        }
        assertTrue("folder order should vary across seeds", orders.map { it.chunked(3).map { g -> g[0][0] } }.toSet().size > 1)
    }

    @Test
    fun `shuffle within folders keeps folder order but randomises songs`() {
        val orders = (1..20).map { seed -> engine(seed).apply { reset(items, ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS) }.drain() }
        orders.forEach { heard ->
            assertEquals(listOf('A', 'B', 'C'), heard.chunked(3).map { g -> g.map { it[0] }.distinct().single() })
        }
        assertTrue(orders.toSet().size > 1)
    }

    @Test
    fun `changing mode keeps the current track and does not repeat played tracks`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF)
        e.next(RepeatMode.OFF, automatic = true) // A2
        e.next(RepeatMode.OFF, automatic = true) // A3
        assertEquals("A3", e.currentId)
        e.setMode(ShuffleMode.SHUFFLE_ALL_SONGS)
        assertEquals("A3", e.currentId)
        val rest = e.upcoming
        assertEquals(6, rest.size)
        assertTrue(rest.none { it in setOf("A1", "A2", "A3") })
    }

    @Test
    fun `switching back to off continues in natural order from the current track`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS, startId = "B2")
        e.setMode(ShuffleMode.SHUFFLE_OFF)
        assertEquals("B2", e.currentId)
        assertEquals(listOf("B3", "C1", "C2", "C3"), e.upcoming)
    }

    @Test
    fun `shuffle folders anchored on a track continues the rest of its folder first`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_FOLDERS, startId = "B2")
        assertEquals("B2", e.currentId)
        assertEquals("B3", e.upcoming.first())
        assertEquals(9, (listOf(e.currentId!!) + e.upcoming).toSet().size)
    }

    @Test
    fun `repeat off ends after the last track`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "C3")
        assertNull(e.next(RepeatMode.OFF, automatic = true))
    }

    @Test
    fun `repeat all wraps in natural order when shuffle is off`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "C3")
        assertEquals("A1", e.next(RepeatMode.ALL, automatic = true))
    }

    @Test
    fun `repeat all with shuffle starts a fresh cycle without repeating the boundary track`() {
        repeat(30) { seed ->
            val e = engine(seed)
            e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
            val first = e.drain()
            val last = first.last()
            val wrapped = e.next(RepeatMode.ALL, automatic = true)
            assertNotEquals(last, wrapped)
            val second = mutableListOf(wrapped!!)
            repeat(8) { second += e.next(RepeatMode.ALL, automatic = true)!! }
            assertEquals(ids.toSet(), second.toSet())
        }
    }

    @Test
    fun `repeat one repeats on completion but manual next moves on`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "A2")
        assertEquals("A2", e.next(RepeatMode.ONE, automatic = true))
        assertEquals("A3", e.next(RepeatMode.ONE, automatic = false))
    }

    @Test
    fun `repeat one manual next wraps at the end`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "C3")
        assertEquals("A1", e.next(RepeatMode.ONE, automatic = false))
    }

    @Test
    fun `previous follows play history in shuffle mode`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
        val a = e.currentId
        val b = e.next(RepeatMode.OFF, false)
        val c = e.next(RepeatMode.OFF, false)
        assertEquals(b, e.previous(RepeatMode.OFF))
        assertEquals(a, e.previous(RepeatMode.OFF))
        // Going forward again replays the same sequence.
        assertEquals(b, e.next(RepeatMode.OFF, false))
        assertEquals(c, e.next(RepeatMode.OFF, false))
    }

    @Test
    fun `previous at the very start returns null unless repeat all wraps`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF)
        assertNull(e.previous(RepeatMode.OFF))
        assertEquals("C3", e.previous(RepeatMode.ALL))
    }

    @Test
    fun `direct selection in shuffle keeps played tracks played and plays the rest once`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
        val played = listOf(e.currentId!!, e.next(RepeatMode.OFF, false)!!)
        val target = ids.first { it !in played }
        e.select(target)
        assertEquals(target, e.currentId)
        val rest = e.upcoming
        assertEquals(ids.size - played.size - 1, rest.size)
        assertTrue(rest.none { it in played || it == target })
        assertEquals(played.last(), e.previous(RepeatMode.OFF))
    }

    @Test
    fun `direct selection with shuffle off jumps in natural order`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF)
        e.select("B3")
        assertEquals(listOf("C1", "C2", "C3"), e.upcoming)
    }

    @Test
    fun `appended tracks are merged into the upcoming cycle`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
        val current = e.currentId
        val added = items + listOf(SequenceItem("D1", "D"), SequenceItem("D2", "D"))
        e.onQueueChanged(added)
        assertEquals(current, e.currentId)
        assertTrue(e.upcoming.containsAll(listOf("D1", "D2")))
        assertEquals(10, e.upcoming.size)
    }

    @Test
    fun `removing the current track advances to the next one in order`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "B1")
        e.onQueueChanged(items.filterNot { it.id == "B1" })
        assertEquals("B2", e.currentId)
    }

    @Test
    fun `removing a future track drops it from the sequence`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS)
        val victim = e.upcoming[2]
        e.onQueueChanged(items.filterNot { it.id == victim })
        assertTrue(victim !in e.upcoming)
        assertEquals(7, e.upcoming.size)
    }

    @Test
    fun `history is bounded`() {
        val many = (1..1200).map { SequenceItem("t$it", "f") }
        val e = engine()
        e.reset(many, ShuffleMode.SHUFFLE_OFF)
        repeat(1100) { e.next(RepeatMode.OFF, true) }
        assertEquals(ShuffleEngine.MAX_HISTORY, e.historySnapshot.size)
    }

    // ---- Folder navigation ----

    @Test
    fun `folder navigation with shuffle off goes to first song of adjacent folders`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "B2")
        assertEquals(ShuffleEngine.FolderNavigation(true, true), e.folderNavigation())
        assertEquals("C1", e.jumpFolder(+1))
        assertEquals(listOf("C2", "C3"), e.upcoming)
        assertEquals(ShuffleEngine.FolderNavigation(true, false), e.folderNavigation())
        assertNull(e.jumpFolder(+1))
        assertEquals("B1", e.jumpFolder(-1))
        assertEquals("A1", e.jumpFolder(-1))
        assertEquals(ShuffleEngine.FolderNavigation(false, true), e.folderNavigation())
        assertNull(e.jumpFolder(-1))
        assertEquals("A1", e.currentId)
    }

    @Test
    fun `single folder disables both directions`() {
        val e = engine()
        e.reset(items.filter { it.folderKey == "B" }, ShuffleMode.SHUFFLE_OFF)
        assertEquals(ShuffleEngine.FolderNavigation(false, false), e.folderNavigation())
        assertNull(e.jumpFolder(+1))
    }

    @Test
    fun `shuffle folders follows the active shuffled folder sequence and starts at original first song`() {
        val e = engine(5)
        e.reset(items, ShuffleMode.SHUFFLE_FOLDERS)
        val before = e.orderSnapshot
        val folderSeq = before.map { it[0] }.distinct()
        val cur = e.currentId!![0]
        val idx = folderSeq.indexOf(cur)
        val nav = e.folderNavigation()
        assertEquals(idx > 0, nav.canPrevious); assertEquals(idx < 2, nav.canNext)
        if (nav.canNext) {
            assertEquals("${folderSeq[idx + 1]}1", e.jumpFolder(+1))
        } else {
            assertEquals("${folderSeq[idx - 1]}1", e.jumpFolder(-1))
        }
        assertEquals(before, e.orderSnapshot) // not regenerated
    }

    @Test
    fun `shuffle all navigates original folder order without regenerating the remaining order`() {
        val e = engine(9)
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS, startId = "B2")
        val upcomingBefore = e.upcoming
        assertEquals("C1", e.jumpFolder(+1))
        assertEquals(upcomingBefore.filter { it != "C1" }, e.upcoming)
        assertEquals("B2", e.previous(RepeatMode.OFF))
    }

    @Test
    fun `shuffle within folders starts with the target folder's first shuffled song`() {
        val e = engine(11)
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "A1")
        e.setMode(ShuffleMode.SHUFFLE_SONGS_WITHIN_FOLDERS)
        val order = e.orderSnapshot
        val expected = order.first { it.startsWith("B") }
        assertEquals(expected, e.jumpFolder(+1))
        assertEquals(order, e.orderSnapshot)
        assertEquals(order.filter { it.startsWith("B") }.drop(1), e.upcoming.take(2))
    }

    @Test
    fun `previous track after a folder jump returns to the track that was playing`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "B2")
        e.jumpFolder(+1)
        assertEquals("B2", e.previous(RepeatMode.OFF))
    }

    @Test
    fun `peekNext is exactly what automatic advance plays, across repeat all cycles, in every mode`() {
        for (mode in ShuffleMode.entries) {
            val e = engine(7)
            e.reset(items, mode)
            repeat(items.size * 3) {
                val before = e.orderSnapshot
                val peeked = e.peekNext(RepeatMode.ALL)
                assertEquals("peek must not reorder ($mode)", before, e.orderSnapshot)
                assertEquals("peek twice is stable ($mode)", peeked, e.peekNext(RepeatMode.ALL))
                assertEquals("$mode", peeked, e.next(RepeatMode.ALL, automatic = true))
            }
            assertEquals(3, e.cycle)
        }
    }

    @Test
    fun `peekNext under repeat one is the current track and under repeat off ends`() {
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_OFF, startId = "C3")
        assertEquals("C3", e.peekNext(RepeatMode.ONE))
        assertNull(e.peekNext(RepeatMode.OFF))
        assertEquals("A1", e.peekNext(RepeatMode.ALL))
        assertEquals(0, e.cycle)
    }

    @Test
    fun `restored played tracks stay out of the upcoming shuffled order`() {
        val played = listOf("A1", "B2", "C3")
        val e = engine()
        e.reset(items, ShuffleMode.SHUFFLE_ALL_SONGS, startId = "B1", played = played)
        assertEquals("B1", e.currentId)
        assertTrue(e.upcoming.none { it in played })
        assertEquals(ids.size - played.size - 1, e.upcoming.size)
    }
}
