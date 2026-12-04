package com.pureplay.player.testutil

import com.pureplay.player.domain.playlist.FileNode
import com.pureplay.player.ui.components.SampleLibrary

/** In-memory file tree for traversal and folder-browser tests. */
class FakeNode(
    override val name: String,
    override val isDirectory: Boolean,
    private val kids: List<FakeNode> = emptyList(),
    override val sizeBytes: Long? = null,
    parentUri: String = "fake:/",
) : FileNode {
    override val uri: String = parentUri.trimEnd('/') + "/" + name
    private val built = kids.map { it.reparent(uri) }
    override suspend fun children(): List<FileNode> = built

    private fun reparent(parent: String): FakeNode = FakeNode(name, isDirectory, kids, sizeBytes, parent)

    fun child(vararg path: String): FakeNode {
        var n: FakeNode = this
        for (p in path) n = n.built.first { it.name == p }
        return n
    }

    companion object {
        fun dir(name: String, vararg children: FakeNode) = FakeNode(name, true, children.toList())
        fun file(name: String, size: Long = 1000) = FakeNode(name, false, sizeBytes = size)

        /** Music/A.R. Rahman/{1992 - Roja, 1995 - Bombay, 2000 - Alaipayuthey} — deliberately shuffled input order. */
        fun rahmanLibrary(): FakeNode {
            val albums = SampleLibrary.structure.entries.reversed().map { (album, files) ->
                dir(album, *files.reversed().map { file(it) }.toTypedArray(), file("cover.jpg"), file(".hidden.flac"))
            }
            return dir("Music", dir("A.R. Rahman", *albums.toTypedArray()))
        }
    }
}
