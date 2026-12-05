package com.pureplay.player.data.repository

import com.pureplay.player.data.database.QueueDao
import com.pureplay.player.data.database.QueueEntity
import com.pureplay.player.data.preferences.SettingsRepository
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.model.Track
import com.pureplay.player.domain.playback.PlaybackPersistence
import com.pureplay.player.domain.playback.SavedSession
import javax.inject.Inject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Singleton

@Singleton
class QueueRepository @Inject constructor(private val dao: QueueDao) {
    private val lock = Mutex()
    /** Last persisted queue and the next free position (positions only need to be increasing). */
    private var last: List<Track>? = null
    private var nextPosition = 0

    suspend fun load(): List<Track> = lock.withLock {
        val rows = dao.all()
        rows.map { it.toTrack() }.also { last = it; nextPosition = (rows.maxOfOrNull { r -> r.position } ?: -1) + 1 }
    }

    /**
     * Persists [queue]. Removing one track or appending tracks touches only those rows; anything else
     * (replace, reorder) rewrites the table. Order is by position, so gaps after removals are fine.
     */
    suspend fun save(queue: List<Track>) = lock.withLock {
        val prev = last
        when {
            prev != null && queue.size == prev.size - 1 && removedOne(prev, queue) != null -> dao.delete(removedOne(prev, queue)!!)
            prev != null && queue.size > prev.size && queue.subList(0, prev.size) == prev -> {
                val added = queue.subList(prev.size, queue.size)
                dao.insertAll(added.mapIndexed { i, t -> QueueEntity.from(nextPosition + i, t) })
                nextPosition += added.size
            }
            prev == queue -> Unit
            else -> { dao.replace(queue.mapIndexed { i, t -> QueueEntity.from(i, t) }); nextPosition = queue.size }
        }
        last = queue
    }

    /** Id of the single track whose removal turns [prev] into [next], or null. */
    private fun removedOne(prev: List<Track>, next: List<Track>): String? {
        val i = prev.indices.firstOrNull { it >= next.size || prev[it] != next[it] } ?: return null
        return if (prev.subList(i + 1, prev.size) == next.subList(i, next.size)) prev[i].id else null
    }
}

@Singleton
class RoomPlaybackPersistence @Inject constructor(
    private val queue: QueueRepository,
    private val settings: SettingsRepository,
) : PlaybackPersistence {
    override suspend fun loadQueue() = queue.load()
    override suspend fun saveQueue(queue: List<Track>) = this.queue.save(queue)
    override suspend fun loadSession(): SavedSession = settings.session()
    override suspend fun saveModes(shuffle: ShuffleMode, repeat: RepeatMode) = settings.saveModes(shuffle, repeat)
    override suspend fun savePosition(trackId: String?, positionMs: Long) = settings.savePosition(trackId, positionMs)
    override suspend fun loadCompleted(): List<String> = settings.completedTracks()
    override suspend fun saveCompleted(ids: List<String>) = settings.saveCompletedTracks(ids)
}
