package com.pureplay.player.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pureplay.player.domain.model.ReceiverDevice
import com.pureplay.player.domain.model.RepeatMode
import com.pureplay.player.domain.model.ShuffleMode
import com.pureplay.player.domain.playback.SavedSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pureplay")

/** Output the user last chose explicitly. Never changed by failures or disconnections. */
enum class PreferredOutput { PHONE, RECEIVER }

/** Authorised receiver as stored on disk. Volume is intentionally never stored. */
data class SavedReceiver(val host: String, val name: String, val model: String?, val udn: String?, val serial: String?)

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {

    private object Keys {
        val SHUFFLE = stringPreferencesKey("shuffle_mode")
        val REPEAT = stringPreferencesKey("repeat_mode")
        val CURRENT_TRACK = stringPreferencesKey("current_track")
        val POSITION = longPreferencesKey("position_ms")
        val LAST_BROWSE = stringPreferencesKey("last_browse")
        val COMPLETED = stringSetPreferencesKey("completed_tracks")
        val PREFERRED_OUTPUT = stringPreferencesKey("preferred_output")
        val RECEIVER_HOST = stringPreferencesKey("receiver_host")
        val RECEIVER_NAME = stringPreferencesKey("receiver_name")
        val RECEIVER_MODEL = stringPreferencesKey("receiver_model")
        val RECEIVER_UDN = stringPreferencesKey("receiver_udn")
        val RECEIVER_SERIAL = stringPreferencesKey("receiver_serial")
    }

    suspend fun session(): SavedSession {
        val p = context.dataStore.data.first()
        return SavedSession(
            shuffle = p[Keys.SHUFFLE]?.let { runCatching { ShuffleMode.valueOf(it) }.getOrNull() } ?: ShuffleMode.SHUFFLE_OFF,
            repeat = p[Keys.REPEAT]?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() } ?: RepeatMode.OFF,
            currentTrackId = p[Keys.CURRENT_TRACK],
            positionMs = p[Keys.POSITION] ?: 0,
        )
    }

    suspend fun saveModes(shuffle: ShuffleMode, repeat: RepeatMode) {
        context.dataStore.edit { it[Keys.SHUFFLE] = shuffle.name; it[Keys.REPEAT] = repeat.name }
    }

    suspend fun savePosition(trackId: String?, positionMs: Long) {
        context.dataStore.edit {
            if (trackId == null) it.remove(Keys.CURRENT_TRACK) else it[Keys.CURRENT_TRACK] = trackId
            it[Keys.POSITION] = positionMs
        }
    }

    /** Track ids completed in the active playback cycle (cleared on replace / new Repeat ALL cycle). */
    suspend fun completedTracks(): List<String> = context.dataStore.data.first()[Keys.COMPLETED]?.toList().orEmpty()
    suspend fun saveCompletedTracks(ids: List<String>) {
        context.dataStore.edit { if (ids.isEmpty()) it.remove(Keys.COMPLETED) else it[Keys.COMPLETED] = ids.toSet() }
    }

    /** Last browsed location: "<treeUri>|<documentId>|<path segments joined by \u001F>". */
    suspend fun lastBrowseLocation(): String? = context.dataStore.data.first()[Keys.LAST_BROWSE]
    suspend fun saveBrowseLocation(value: String?) {
        context.dataStore.edit { if (value == null) it.remove(Keys.LAST_BROWSE) else it[Keys.LAST_BROWSE] = value }
    }

    /** Null when never chosen (older installs: a saved receiver then implies RECEIVER). */
    suspend fun preferredOutput(): PreferredOutput? =
        context.dataStore.data.first()[Keys.PREFERRED_OUTPUT]?.let { runCatching { PreferredOutput.valueOf(it) }.getOrNull() }

    suspend fun savePreferredOutput(output: PreferredOutput) {
        context.dataStore.edit { it[Keys.PREFERRED_OUTPUT] = output.name }
    }

    suspend fun savedReceiver(): SavedReceiver? {
        val p = context.dataStore.data.first()
        val host = p[Keys.RECEIVER_HOST] ?: return null
        return SavedReceiver(host, p[Keys.RECEIVER_NAME].orEmpty(), p[Keys.RECEIVER_MODEL], p[Keys.RECEIVER_UDN], p[Keys.RECEIVER_SERIAL])
    }

    suspend fun saveReceiver(device: ReceiverDevice?) {
        context.dataStore.edit {
            if (device == null) {
                listOf(Keys.RECEIVER_HOST, Keys.RECEIVER_NAME, Keys.RECEIVER_MODEL, Keys.RECEIVER_UDN, Keys.RECEIVER_SERIAL).forEach(it::remove)
            } else {
                it[Keys.RECEIVER_HOST] = device.host
                it[Keys.RECEIVER_NAME] = device.displayName
                device.modelName?.let { m -> it[Keys.RECEIVER_MODEL] = m } ?: it.remove(Keys.RECEIVER_MODEL)
                device.udn?.let { u -> it[Keys.RECEIVER_UDN] = u } ?: it.remove(Keys.RECEIVER_UDN)
                device.serial?.let { s -> it[Keys.RECEIVER_SERIAL] = s } ?: it.remove(Keys.RECEIVER_SERIAL)
            }
        }
    }
}
