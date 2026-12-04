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
}
