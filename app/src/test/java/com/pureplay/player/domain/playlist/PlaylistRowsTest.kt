package com.pureplay.player.domain.playlist

import com.pureplay.player.domain.model.Track
import com.pureplay.player.ui.components.SampleLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistRowsTest {

    private fun t(path: List<String>, name: String) = Track(id = (path + name).joinToString("/"), uri = name, fileName = name, folderPath = path, title = name)

    @Test
    fun `common artist prefix is hidden and album headers are shown once`() {
        val rows = PlaylistRows.build(SampleLibrary.tracks)
        val headers = rows.filterIsInstance<PlaylistRow.FolderHeader>()
        assertEquals(listOf("1992 - Roja", "1995 - Bombay", "2000 - Alaipayuthey"), headers.map { it.name })
        assertEquals(12, rows.size)
        assertEquals(listOf(0, 0, 0), headers.map { it.depth })
        assertEquals("Chinna Chinna Aasai", (rows[1] as PlaylistRow.TrackRow).track.title)
    }

    @Test
    fun `nested folders are indented and repeated parents are not re-emitted`() {
        val queue = listOf(
            t(listOf("Lib", "Artist", "CD1"), "a"),
            t(listOf("Lib", "Artist", "CD2"), "b"),
            t(listOf("Lib", "Other"), "c"),
        )
        val rows = PlaylistRows.build(queue)
        val desc = rows.map { if (it is PlaylistRow.FolderHeader) "H${it.depth}:${it.name}" else "T${it.depth}:${(it as PlaylistRow.TrackRow).track.title}" }
        assertEquals(listOf("H0:Artist", "H1:CD1", "T1:a", "H1:CD2", "T1:b", "H0:Other", "T0:c"), desc)
    }

    @Test
    fun `single folder queue still shows its header`() {
        val rows = PlaylistRows.build(listOf(t(listOf("Music", "Roja"), "1"), t(listOf("Music", "Roja"), "2")))
        assertEquals("Roja", (rows.first() as PlaylistRow.FolderHeader).name)
        assertEquals(3, rows.size)
    }

    @Test
    fun `row keys are unique even when a folder reappears later in the queue`() {
        val queue = listOf(t(listOf("M", "A"), "1"), t(listOf("M", "B"), "2"), t(listOf("M", "A"), "3"))
        val rows = PlaylistRows.build(queue)
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }

    private fun id(title: String) = SampleLibrary.tracks.first { it.title == title }.id

    @Test
    fun `statuses keep the hierarchy and mark played, current, next and completed folders`() {
        val rows = PlaylistRows.build(SampleLibrary.tracks)
        val done = listOf("Chinna Chinna Aasai", "Kadhal Rojave", "Pudhu Vellai Mazhai", "Kannalane", "Uyire Uyire", "Andha Arabic Kadaloram").map(::id).toSet()
        val e = PlaylistRows.withStatus(rows, done, id("Pachai Nirame"), id("Snehithane"), isPlaying = true)
        assertEquals(rows.map { it.key }, e.map { it.key })
        val folders = e.filterIsInstance<PlaylistEntry.Folder>().associate { it.name to it.completed }
        assertEquals(mapOf("1992 - Roja" to true, "1995 - Bombay" to true, "2000 - Alaipayuthey" to false), folders)
        val songs = e.filterIsInstance<PlaylistEntry.Song>().associate { it.title to it.status }
        assertEquals(SongStatus.PLAYED, songs["Kannalane"])
        assertEquals(SongStatus.PLAYING, songs["Pachai Nirame"])
        assertEquals(SongStatus.NEXT, songs["Snehithane"])
        assertEquals(SongStatus.UPCOMING, songs["Yaro Yarodi"])
        // Paused, and Repeat ONE (next == current) shows no conflicting Next label.
        val paused = PlaylistRows.withStatus(rows, emptySet(), id("Pachai Nirame"), id("Pachai Nirame"), isPlaying = false)
        assertEquals(SongStatus.PAUSED, paused.filterIsInstance<PlaylistEntry.Song>().first { it.title == "Pachai Nirame" }.status)
        assertTrue(paused.none { it is PlaylistEntry.Song && it.status == SongStatus.NEXT })
    }

    @Test
    fun `nested folders complete only when every track below them completed`() {
        val q = listOf(
            t(listOf("Music", "Rahman", "Roja"), "1"), t(listOf("Music", "Rahman", "Roja", "Bonus"), "2"),
            t(listOf("Music", "Rahman", "Bombay"), "3"),
        )
        val rows = PlaylistRows.build(q)
        fun done(vararg ids: String) = PlaylistRows.withStatus(rows, ids.toSet(), null, null, false)
            .filterIsInstance<PlaylistEntry.Folder>().filter { it.completed }.map { it.name }
        assertEquals(listOf("Bonus"), done(q[1].id))
        assertEquals(listOf("Roja", "Bonus"), done(q[0].id, q[1].id))
        assertEquals(PlaylistSummary(3, 2), PlaylistRows.summary(q.map { it.id }, setOf(q[0].id, q[1].id)))
        assertEquals(1, PlaylistSummary(3, 2).remaining)
    }
}
