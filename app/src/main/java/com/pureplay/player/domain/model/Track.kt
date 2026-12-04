package com.pureplay.player.domain.model

/** Audio container/codec families PurePlay recognises. */
enum class AudioFormat(val label: String, val mimeType: String, val lossless: Boolean) {
    FLAC("FLAC", "audio/flac", true),
    WAV("WAV", "audio/wav", true),
    AIFF("AIFF", "audio/aiff", true),
    ALAC("ALAC", "audio/mp4", true),
    AAC("AAC", "audio/mp4", false),
    DSF("DSD", "audio/dsf", true),
    DFF("DSD", "audio/dff", true),
    UNKNOWN("Unknown", "application/octet-stream", false);

    companion object {
        val SUPPORTED_EXTENSIONS = setOf("flac", "wav", "aif", "aiff", "m4a", "dsf", "dff")

        fun fromExtension(name: String): AudioFormat = when (name.substringAfterLast('.', "").lowercase()) {
            "flac" -> FLAC
            "wav" -> WAV
            "aif", "aiff" -> AIFF
            // An .m4a may hold ALAC or AAC; the metadata parser refines this.
            "m4a" -> ALAC
            "dsf" -> DSF
            "dff" -> DFF
            else -> UNKNOWN
        }

        fun isSupportedFile(name: String): Boolean =
            name.substringAfterLast('.', "").lowercase() in SUPPORTED_EXTENSIONS
    }
}

/**
 * A single playable file in the active queue.
 *
 * [folderPath] is the chain of directory names from the user-authorised root down to the
 * directory containing the file. It is what lets the playlist preserve folder hierarchy.
 */
data class Track(
    val id: String,
    val uri: String,
    val fileName: String,
    val folderPath: List<String>,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val format: AudioFormat = AudioFormat.fromExtension(fileName),
    val bitDepth: Int? = null,
    val sampleRateHz: Int? = null,
    val bitrateBps: Long? = null,
    val channels: Int? = null,
    val sizeBytes: Long? = null,
) {
    val folderKey: String get() = folderPath.joinToString("/")

    companion object {
        private val LEADING_TRACK_NUMBER = Regex("""^\s*\d{1,3}\s*[-._ ]\s*""")

        /** Display title from a filename when tags are missing: "01 Kannalane.flac" -> "Kannalane". */
        fun titleFromFileName(fileName: String): String {
            val base = fileName.substringBeforeLast('.')
            return base.replaceFirst(LEADING_TRACK_NUMBER, "").ifBlank { base }
        }
    }
}

enum class ShuffleMode(val label: String) {
    SHUFFLE_ALL_SONGS("Shuffle all songs"),
    SHUFFLE_FOLDERS("Shuffle folders"),
    SHUFFLE_SONGS_WITHIN_FOLDERS("Shuffle songs within folders"),
    SHUFFLE_OFF("Shuffle off");

    fun next(): ShuffleMode = when (this) {
        SHUFFLE_ALL_SONGS -> SHUFFLE_FOLDERS
        SHUFFLE_FOLDERS -> SHUFFLE_SONGS_WITHIN_FOLDERS
        SHUFFLE_SONGS_WITHIN_FOLDERS -> SHUFFLE_OFF
        SHUFFLE_OFF -> SHUFFLE_ALL_SONGS
    }
}

enum class RepeatMode(val label: String) {
    OFF("Repeat off"),
    ALL("Repeat all"),
    ONE("Repeat one");

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}
