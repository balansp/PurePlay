package com.pureplay.player.domain.playlist

import com.pureplay.player.domain.model.Track

/** One visible row of the hierarchical playlist. */
sealed interface PlaylistRow {
    val key: String
    val depth: Int

    data class FolderHeader(val name: String, val pathKey: String, override val depth: Int) : PlaylistRow {
        override val key: String get() = "folder:$pathKey"
    }

    data class TrackRow(val track: Track, val queueIndex: Int, override val depth: Int) : PlaylistRow {
        override val key: String get() = "track:${track.id}"
    }
}

object PlaylistRows {

    /**
     * Builds header + track rows in queue order. The common folder prefix shared by every
     * track (e.g. "Music/A.R. Rahman") is hidden, so headers start at the first level that
     * differs. Deeper levels are indented. A header is emitted whenever the folder changes.
     */
    fun build(queue: List<Track>): List<PlaylistRow> {
        if (queue.isEmpty()) return emptyList()
        val base = commonPrefixLength(queue.map { it.folderPath })
        val rows = ArrayList<PlaylistRow>(queue.size + 16)
        var previous: List<String>? = null
        queue.forEachIndexed { index, track ->
            val path = track.folderPath
            if (path != previous) {
                val shared = previous?.let { sharedPrefix(it, path) } ?: 0
                val from = maxOf(base, shared)
                for (level in from until path.size) {
                    rows += PlaylistRow.FolderHeader(
                        name = path[level],
                        pathKey = path.subList(0, level + 1).joinToString("/") + "#$index",
                        depth = level - base,
                    )
                }
                previous = path
            }
            // Tracks align with their folder header's depth.
            rows += PlaylistRow.TrackRow(track, index, depth = (path.size - base - 1).coerceAtLeast(0))
        }
        return rows
    }

    private fun sharedPrefix(a: List<String>, b: List<String>): Int {
        var i = 0
        while (i < a.size && i < b.size && a[i] == b[i]) i++
        return i
    }

    private fun commonPrefixLength(paths: List<List<String>>): Int {
        var len = paths.first().size
        for (p in paths) len = minOf(len, sharedPrefix(paths.first(), p))
        // If every track is in the same single folder, still show that folder's header.
        return if (paths.all { it.size == len } && len > 0) len - 1 else len
    }
}
