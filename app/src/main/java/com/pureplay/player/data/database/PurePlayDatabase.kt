package com.pureplay.player.data.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track

@Entity(tableName = "queue")
data class QueueEntity(
    @PrimaryKey val position: Int,
    val trackId: String,
    val uri: String,
    val fileName: String,
    /** Folder chain joined with '\u001F' (unit separator) so names may contain '/'. */
    val folderPath: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val format: String,
    val bitDepth: Int?,
    val sampleRateHz: Int?,
    val bitrateBps: Long?,
    val channels: Int?,
    val sizeBytes: Long?,
) {
    fun toTrack() = Track(
        id = trackId, uri = uri, fileName = fileName,
        folderPath = if (folderPath.isEmpty()) emptyList() else folderPath.split(SEP),
        title = title, artist = artist, album = album, durationMs = durationMs,
        format = runCatching { AudioFormat.valueOf(format) }.getOrDefault(AudioFormat.fromExtension(fileName)),
        bitDepth = bitDepth, sampleRateHz = sampleRateHz, bitrateBps = bitrateBps, channels = channels, sizeBytes = sizeBytes,
    )

    companion object {
        const val SEP = "\u001F"
        fun from(position: Int, t: Track) = QueueEntity(
            position, t.id, t.uri, t.fileName, t.folderPath.joinToString(SEP), t.title, t.artist, t.album,
            t.durationMs, t.format.name, t.bitDepth, t.sampleRateHz, t.bitrateBps, t.channels, t.sizeBytes,
        )
    }
}

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue ORDER BY position")
    suspend fun all(): List<QueueEntity>

    @Insert
    suspend fun insertAll(items: List<QueueEntity>)

    @Query("DELETE FROM queue")
    suspend fun clear()

    @Query("DELETE FROM queue WHERE trackId = :trackId")
    suspend fun delete(trackId: String)

    @Transaction
    suspend fun replace(items: List<QueueEntity>) {
        clear()
        items.chunked(500).forEach { insertAll(it) }
    }
}

@Database(entities = [QueueEntity::class], version = 1, exportSchema = true)
abstract class PurePlayDatabase : RoomDatabase() {
    abstract fun queueDao(): QueueDao
}
