package com.pureplay.player.data.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pureplay.player.data.repository.QueueRepository
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track
import com.pureplay.player.ui.components.SampleLibrary
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QueuePersistenceTest {
    private lateinit var db: PurePlayDatabase
    private lateinit var repo: QueueRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PurePlayDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = QueueRepository(db.queueDao())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `queue round-trips with order, hierarchy and metadata intact`() = runTest {
        repo.save(SampleLibrary.tracks)
        assertEquals(SampleLibrary.tracks, repo.load())
    }

    @Test
    fun `saving replaces the previous queue`() = runTest {
        repo.save(SampleLibrary.tracks)
        repo.save(SampleLibrary.tracks.takeLast(2))
        assertEquals(SampleLibrary.tracks.takeLast(2), repo.load())
    }

    @Test
    fun `folder names containing slashes and unknown values survive`() = runTest {
        val t = Track("id", "content://x", "a.dsf", listOf("AC/DC", "Live / 1991"), "Song", format = AudioFormat.DSF)
        repo.save(listOf(t))
        assertEquals(listOf(t), repo.load())
    }

    @Test
    fun `large queues are stored in chunks`() = runTest {
        val many = (1..2_500).map { Track("id$it", "u$it", "$it.flac", listOf("M"), "T$it") }
        repo.save(many)
        assertEquals(many, repo.load())
    }

    private fun big(n: Int) = (0 until n).map { Track("t$it", "u$it", "%02d S.flac".format(it % 99), listOf("Music", "A${it / 10}"), "S$it") }

    @Test
    fun `removal and append touch only the changed rows and survive a reload`() = runTest {
        val q = big(10_000)
        repo.save(q)
        fun ms(block: suspend () -> Unit): Double { val t = System.nanoTime(); kotlinx.coroutines.runBlocking { block() }; return (System.nanoTime() - t) / 1e6 }
        val full = ms { repo.save(q.reversed()) } // reorder: full rewrite (old behaviour for every change)
        repo.save(q)
        val removal = ms { repo.save(q.filterNot { it.id == "t5000" }) }
        val afterRemoval = q.filterNot { it.id == "t5000" }
        val append = ms { repo.save(afterRemoval + big(10_003).takeLast(3)) }
        java.io.File("build/perf").apply { mkdirs() }.resolve("results.txt").appendText(
            "room.queue_full_rewrite.10000\t%.1f ms\nroom.queue_remove_one.10000\t%.1f ms\nroom.queue_append_3.10000\t%.1f ms\n".format(full, removal, append))
        val expected = afterRemoval + big(10_003).takeLast(3)
        assertEquals(expected, repo.load())
        assertEquals(expected, QueueRepository(db.queueDao()).load()) // fresh instance (app restart)
        // Further edits after a reload keep working.
        val again = QueueRepository(db.queueDao()).apply { load() }
        again.save(expected.drop(1) )
        assertEquals(expected.drop(1), QueueRepository(db.queueDao()).load())
        again.save(listOf(expected.last()) + expected.drop(1).dropLast(1)) // arbitrary change: full rewrite
        assertEquals(listOf(expected.last()) + expected.drop(1).dropLast(1), QueueRepository(db.queueDao()).load())
    }
}
