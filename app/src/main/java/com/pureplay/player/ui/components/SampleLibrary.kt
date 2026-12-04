package com.pureplay.player.ui.components

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track

/**
 * Preview / test fixture: Tamil A. R. Rahman songs (titles only — no audio or artwork is bundled).
 */
object SampleLibrary {
    private val albums = listOf(
        "1992 - Roja" to listOf("01 Chinna Chinna Aasai.flac", "02 Kadhal Rojave.flac", "03 Pudhu Vellai Mazhai.flac"),
        "1995 - Bombay" to listOf("01 Kannalane.flac", "02 Uyire Uyire.flac", "03 Andha Arabic Kadaloram.flac"),
        "2000 - Alaipayuthey" to listOf("01 Pachai Nirame.flac", "02 Snehithane.flac", "03 Yaro Yarodi.flac"),
    )

    /** Folder layout: Music/A.R. Rahman/<album>/<file>. */
    val structure: Map<String, List<String>> = albums.toMap()

    val tracks: List<Track> = albums.flatMap { (album, files) ->
        files.map { file ->
            val albumName = album.substringAfter(" - ")
            Track(
                id = "$album/$file",
                uri = "content://sample/$album/$file",
                fileName = file,
                folderPath = listOf("Music", "A.R. Rahman", album),
                title = Track.titleFromFileName(file),
                artist = "A. R. Rahman",
                album = albumName,
                durationMs = 360_000,
                format = AudioFormat.FLAC,
                bitDepth = 16,
                sampleRateHz = 44_100,
                bitrateBps = 1_000_000,
                channels = 2,
                sizeBytes = 45_000_000,
            )
        }
    }

    val pachaiNirame: Track get() = tracks.first { it.title == "Pachai Nirame" }
}
