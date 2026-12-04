package com.pureplay.player.domain.playlist

import com.pureplay.player.testutil.FakeNode
import com.pureplay.player.testutil.FakeNode.Companion.dir
import com.pureplay.player.testutil.FakeNode.Companion.file
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistDomainTest {

    @Test
    fun `natural order sorts numbers by value and ignores case`() {
        val input = listOf("10 Song.flac", "2 song.flac", "1 Song.flac", "02 Other.flac", "Track 9", "track 10", "B", "a")
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(listOf("1 Song.flac", "02 Other.flac", "2 song.flac", "10 Song.flac", "a", "B", "Track 9", "track 10"), sorted)
    }

    @Test
    fun `natural order is a total order with deterministic ties`() {
        assertTrue(NaturalOrderComparator.compare("1", "01") < 0)
        assertTrue(NaturalOrderComparator.compare("Abc", "abc") != 0)
        assertEquals(0, NaturalOrderComparator.compare("same", "same"))
        assertTrue(NaturalOrderComparator.compare("99999999999999999999 a", "100000000000000000000 a") < 0)
    }

    @Test
    fun `selecting the artist folder loads nine tracks in hierarchical order`() = runTest {
        val music = FakeNode.rahmanLibrary()
        val found = FolderTraversal.collect(music.child("A.R. Rahman"), listOf("Music"))
        assertEquals(
            listOf(
                "01 Chinna Chinna Aasai.flac", "02 Kadhal Rojave.flac", "03 Pudhu Vellai Mazhai.flac",
                "01 Kannalane.flac", "02 Uyire Uyire.flac", "03 Andha Arabic Kadaloram.flac",
                "01 Pachai Nirame.flac", "02 Snehithane.flac", "03 Yaro Yarodi.flac",
            ),
            found.map { it.node.name },
        )
        assertEquals(listOf("Music", "A.R. Rahman", "1992 - Roja"), found.first().folderPath)
        assertEquals(listOf("Music", "A.R. Rahman", "2000 - Alaipayuthey"), found.last().folderPath)
    }

    @Test
    fun `traversal is depth first with files before subfolders and skips unsupported and hidden files`() = runTest {
        val root = dir("Root",
            dir("B", file("2.flac"), dir("Inner", file("x.wav")), file("1.flac")),
            file("z.flac"), file("readme.txt"), file(".a.flac"),
            dir("A", file("a.dsf"), file("b.m4a")),
        )
        val found = FolderTraversal.collect(root)
        assertEquals(listOf("z.flac", "a.dsf", "b.m4a", "1.flac", "2.flac", "x.wav"), found.map { it.node.name })
        assertEquals(listOf("Root", "B", "Inner"), found.last().folderPath)
    }

    @Test
    fun `nested selections are dropped when a parent folder is selected`() {
        val music = FakeNode.rahmanLibrary()
        val artist = music.child("A.R. Rahman")
        val roja = artist.child("1992 - Roja")
        val song = roja.child("01 Chinna Chinna Aasai.flac")
        val selections = listOf(
            BrowserSelection(roja, listOf("Music", "A.R. Rahman", "1992 - Roja")),
            BrowserSelection(song, listOf("Music", "A.R. Rahman", "1992 - Roja")),
            BrowserSelection(artist, listOf("Music", "A.R. Rahman")),
        )
        val resolved = SelectionResolver.removeNested(selections)
        assertEquals(listOf(artist.uri), resolved.map { it.node.uri })
    }

    @Test
    fun `sibling selections are kept in natural browse order`() {
        val artist = FakeNode.rahmanLibrary().child("A.R. Rahman")
        val bombay = BrowserSelection(artist.child("1995 - Bombay"), listOf("Music", "A.R. Rahman", "1995 - Bombay"))
        val roja = BrowserSelection(artist.child("1992 - Roja"), listOf("Music", "A.R. Rahman", "1992 - Roja"))
        assertEquals(listOf("1992 - Roja", "1995 - Bombay"), SelectionResolver.removeNested(listOf(bombay, roja)).map { it.node.name })
    }

    @Test
    fun `dedupe keeps first occurrence`() {
        assertEquals(listOf("a", "b", "c"), SelectionResolver.dedupe(listOf("a", "b", "a", "c", "b")) { it })
    }
}
