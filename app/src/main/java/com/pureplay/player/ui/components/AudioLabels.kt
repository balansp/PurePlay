package com.pureplay.player.ui.components

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track
import java.util.Locale

/** Text formatting for audio facts. Only real values are shown; unknowns are omitted or labelled. */
object AudioLabels {

    const val UNKNOWN = "Unknown"

    /** "FLAC · 16-bit / 44.1 kHz", "DSD64 · 2.8224 MHz", or just "FLAC" when nothing else is known. */
    fun qualityLine(track: Track): String {
        val isDsd = track.format == AudioFormat.DSF || track.format == AudioFormat.DFF
        if (isDsd) {
            val rate = track.sampleRateHz ?: return "DSD"
            val multiple = (rate / 44_100.0).let { Math.round(it).toInt() }
            return "DSD$multiple · ${mhz(rate)}"
        }
        val parts = listOfNotNull(
            track.bitDepth?.let { "$it-bit" },
            track.sampleRateHz?.let { khz(it) },
        )
        return if (parts.isEmpty()) track.format.label else "${track.format.label} · ${parts.joinToString(" / ")}"
    }

    fun khz(hz: Int): String {
        val k = hz / 1000.0
        val text = if (k % 1.0 == 0.0) k.toInt().toString() else String.format(Locale.US, "%.1f", k).trimEnd('0').trimEnd('.')
        return "$text kHz"
    }

    fun mhz(hz: Int): String = String.format(Locale.US, "%.4f", hz / 1_000_000.0).trimEnd('0').trimEnd('.') + " MHz"

    /** "1:30", "1:02:03". */
    fun time(ms: Long): String {
        val total = (ms.coerceAtLeast(0)) / 1000
        val h = total / 3600
        val m = (total / 60) % 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun bytes(size: Long?): String {
        size ?: return UNKNOWN
        if (size < 1024) return "$size B"
        val kb = size / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return if (mb < 1024) String.format(Locale.US, "%.1f MB", mb) else String.format(Locale.US, "%.2f GB", mb / 1024)
    }

    fun bitrate(bps: Long?): String = bps?.let { "${(it + 500) / 1000} kbps" } ?: UNKNOWN

    fun channels(n: Int?): String = when (n) {
        null -> UNKNOWN
        1 -> "1 (mono)"
        2 -> "2 (stereo)"
        else -> n.toString()
    }

    /** "Alaipayuthey · A. R. Rahman" (album first, as in the reference design). */
    fun subtitle(track: Track): String = listOfNotNull(track.album, track.artist).joinToString(" · ").ifEmpty { track.folderPath.lastOrNull().orEmpty() }
}
