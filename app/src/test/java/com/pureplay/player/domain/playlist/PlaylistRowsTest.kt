package com.pureplay.player.domain.playlist

import com.pureplay.player.domain.model.Track
import com.pureplay.player.ui.components.SampleLibrary
import org.junit.Assert.assertEquals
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
}
