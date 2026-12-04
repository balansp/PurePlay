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
import javax.inject.Singleton

@Singleton
class QueueRepository @Inject constructor(private val dao: QueueDao) {
    suspend fun load(): List<Track> = dao.all().map { it.toTrack() }
    suspend fun save(queue: List<Track>) = dao.replace(queue.mapIndexed { i, t -> QueueEntity.from(i, t) })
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
