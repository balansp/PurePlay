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

/** Playback state of one song row in the Active Playlist. */
enum class SongStatus { PLAYED, PLAYING, PAUSED, NEXT, UPCOMING }

/** Immutable Active Playlist row: hierarchy from [PlaylistRow], status from the playback engine. */
sealed interface PlaylistEntry {
    val key: String

    data class Folder(override val key: String, val name: String, val depth: Int, val completed: Boolean) : PlaylistEntry
    data class Song(override val key: String, val trackId: String, val title: String, val depth: Int, val status: SongStatus) : PlaylistEntry
}

data class PlaylistSummary(val songs: Int, val played: Int) {
    /** Includes the current track until it completes. */
    val remaining: Int get() = songs - played
}

object PlaylistRows {

    /**
     * Applies playback status to [rows] (visible hierarchical order, independent of shuffle).
     * Played = confirmed completions only; Next = the engine's actual next track (never the current
     * one, so Repeat ONE shows no conflicting label). A folder is completed when every track below it
     * (including subfolders) completed. Single pass, O(rows × depth).
     */
    fun withStatus(
        rows: List<PlaylistRow>,
        completed: Set<String>,
        currentId: String?,
        nextId: String?,
        isPlaying: Boolean,
    ): List<PlaylistEntry> {
        val out = arrayOfNulls<PlaylistEntry>(rows.size)
        // Open folder headers: (index in rows, depth, all tracks done so far).
        val open = ArrayList<IntArray>()
        fun close(downTo: Int) {
            while (open.isNotEmpty() && open.last()[1] >= downTo) {
                val (i, _, done) = open.removeAt(open.lastIndex)
                val h = rows[i] as PlaylistRow.FolderHeader
                out[i] = PlaylistEntry.Folder(h.key, h.name, h.depth, done == 1)
            }
        }
        rows.forEachIndexed { i, row ->
            when (row) {
                is PlaylistRow.FolderHeader -> { close(row.depth); open += intArrayOf(i, row.depth, 1) }
                is PlaylistRow.TrackRow -> {
                    val id = row.track.id
                    if (id !in completed) for (f in open) f[2] = 0
                    val status = when {
                        id == currentId -> if (isPlaying) SongStatus.PLAYING else SongStatus.PAUSED
                        id == nextId -> SongStatus.NEXT
                        id in completed -> SongStatus.PLAYED
                        else -> SongStatus.UPCOMING
                    }
                    out[i] = PlaylistEntry.Song(row.key, id, row.track.title, row.depth, status)
                }
            }
        }
        close(Int.MIN_VALUE)
        return out.map { it!! }
    }

    fun summary(queueIds: Collection<String>, completed: Set<String>) =
        PlaylistSummary(queueIds.size, queueIds.count { it in completed })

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
