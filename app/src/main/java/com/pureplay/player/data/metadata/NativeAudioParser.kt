package com.pureplay.player.data.metadata

import com.pureplay.player.domain.model.AudioFormat

/** Random-access reader so parsers can reach headers anywhere in large files without loading them. */
interface ByteReader {
    val size: Long
    /** Reads up to [length] bytes at [offset]; may return fewer at EOF. */
    fun read(offset: Long, length: Int): ByteArray
}

class ArrayByteReader(private val data: ByteArray) : ByteReader {
    override val size: Long get() = data.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset >= data.size) return ByteArray(0)
        val end = minOf(data.size.toLong(), offset + length).toInt()
        return data.copyOfRange(offset.toInt(), end)
    }
}

/** Technical stream properties read from the container itself. Null fields are genuinely unknown. */
data class StreamInfo(
    val format: AudioFormat,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val durationMs: Long? = null,
)

/**
 * Native header parsers. They only read; they never decode audio.
 * Sources: FLAC format spec (STREAMINFO), RIFF/WAVE fmt chunk, AIFF COMM chunk,
 * Sony DSF spec v1.01, ISO/IEC 14496-12 sample entries + Apple ALACSpecificConfig.
 */
object NativeAudioParser {

    fun parse(fileName: String, reader: ByteReader): StreamInfo? = runCatching {
        when (AudioFormat.fromExtension(fileName)) {
            AudioFormat.FLAC -> parseFlac(reader)
            AudioFormat.WAV -> parseWav(reader)
            AudioFormat.AIFF -> parseAiff(reader)
            AudioFormat.DSF -> parseDsf(reader)
            AudioFormat.DFF -> StreamInfo(AudioFormat.DFF, bitDepth = 1)
            AudioFormat.ALAC, AudioFormat.AAC -> parseMp4(reader)
            AudioFormat.UNKNOWN -> null
        }
    }.getOrNull()

    fun parseFlac(r: ByteReader): StreamInfo? {
        var offset = 0L
        var head = r.read(0, 10)
        // Skip a leading ID3v2 tag if present.
        if (head.size >= 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            val tagSize = ((head[6].toInt() and 0x7F) shl 21) or ((head[7].toInt() and 0x7F) shl 14) or
                ((head[8].toInt() and 0x7F) shl 7) or (head[9].toInt() and 0x7F)
            offset = 10L + tagSize
            head = r.read(offset, 4)
        }
        if (String(r.read(offset, 4), Charsets.ISO_8859_1) != "fLaC") return null
        val block = r.read(offset + 4, 4 + 34)
        if (block.size < 38 || (block[0].toInt() and 0x7F) != 0) return null
        val s = block.copyOfRange(4, 38)
        val sampleRate = ((s[10].u() shl 12) or (s[11].u() shl 4) or (s[12].u() shr 4))
        val channels = ((s[12].u() shr 1) and 0x07) + 1
        val bits = (((s[12].u() and 0x01) shl 4) or (s[13].u() shr 4)) + 1
        val totalSamples = ((s[13].u() and 0x0F).toLong() shl 32) or (s[14].u().toLong() shl 24) or
            (s[15].u().toLong() shl 16) or (s[16].u().toLong() shl 8) or s[17].u().toLong()
        val duration = if (sampleRate > 0 && totalSamples > 0) totalSamples * 1000 / sampleRate else null
        return StreamInfo(AudioFormat.FLAC, sampleRate.takeIf { it > 0 }, bits, channels, duration)
    }

    fun parseWav(r: ByteReader): StreamInfo? {
        val riff = r.read(0, 12)
        if (riff.size < 12 || String(riff, 0, 4, Charsets.ISO_8859_1) !in setOf("RIFF", "RF64") || String(riff, 8, 4, Charsets.ISO_8859_1) != "WAVE") return null
        var pos = 12L
        var fmt: ByteArray? = null
        var dataSize: Long? = null
        var guard = 0
        while (pos + 8 <= r.size && guard++ < 64) {
            val h = r.read(pos, 8)
            if (h.size < 8) break
            val id = String(h, 0, 4, Charsets.ISO_8859_1)
            val size = h.le32(4)
            when (id) {
                "fmt " -> fmt = r.read(pos + 8, minOf(size, 40L).toInt())
                "data" -> { dataSize = size; if (fmt != null) break }
            }
            pos += 8 + size + (size and 1)
        }
        val f = fmt ?: return null
        if (f.size < 16) return null
        val channels = f.le16(2)
        val sampleRate = f.le32(4).toInt()
        val byteRate = f.le32(8)
        val bits = f.le16(14)
        val duration = if (dataSize != null && byteRate > 0) dataSize * 1000 / byteRate else null
        return StreamInfo(AudioFormat.WAV, sampleRate, bits, channels, duration)
    }

    fun parseAiff(r: ByteReader): StreamInfo? {
        val form = r.read(0, 12)
        if (form.size < 12 || String(form, 0, 4, Charsets.ISO_8859_1) != "FORM") return null
        val type = String(form, 8, 4, Charsets.ISO_8859_1)
        if (type != "AIFF" && type != "AIFC") return null
        var pos = 12L
        var guard = 0
        while (pos + 8 <= r.size && guard++ < 64) {
            val h = r.read(pos, 8)
            if (h.size < 8) break
            val id = String(h, 0, 4, Charsets.ISO_8859_1)
            val size = h.be32(4)
            if (id == "COMM") {
                val c = r.read(pos + 8, 18)
                if (c.size < 18) return null
                val channels = c.be16(0)
                val frames = c.be32(2)
                val bits = c.be16(6)
                val rate = extended80ToDouble(c.copyOfRange(8, 18))
                val duration = if (rate > 0) (frames * 1000 / rate).toLong() else null
                return StreamInfo(AudioFormat.AIFF, rate.toInt(), bits, channels, duration)
            }
            pos += 8 + size + (size and 1)
        }
        return null
    }

    fun parseDsf(r: ByteReader): StreamInfo? {
        val h = r.read(0, 28 + 52)
        if (h.size < 80 || String(h, 0, 4, Charsets.ISO_8859_1) != "DSD " || String(h, 28, 4, Charsets.ISO_8859_1) != "fmt ") return null
        val channels = h.le32(28 + 24).toInt()
        val sampleRate = h.le32(28 + 28).toInt()
        val bits = h.le32(28 + 32).toInt()
        val sampleCount = h.le64(28 + 36)
        val duration = if (sampleRate > 0) sampleCount * 1000 / sampleRate else null
        return StreamInfo(AudioFormat.DSF, sampleRate, bits, channels, duration)
    }

    /** Walks moov/trak/mdia/minf/stbl/stsd to find an 'alac' or 'mp4a' sample entry. */
    fun parseMp4(r: ByteReader): StreamInfo? {
        val path = listOf("moov", "trak", "mdia", "minf", "stbl", "stsd")
        var start = 0L
        var end = r.size
        var mdhdDuration: Long? = null
        for (name in path) {
            val box = findBox(r, start, end, name) ?: return null
            if (name == "mdia") {
                findBox(r, box.first, box.second, "mdhd")?.let { (s, _) ->
                    val m = r.read(s, 32)
                    if (m.isNotEmpty()) {
                        mdhdDuration = if (m[0].toInt() == 1 && m.size >= 32) {
                            val ts = m.be32(20); val d = m.be64(24); if (ts > 0) d * 1000 / ts else null
                        } else if (m.size >= 20) {
                            val ts = m.be32(12); val d = m.be32(16); if (ts > 0) d * 1000 / ts else null
                        } else null
                    }
                }
            }
            start = box.first
            end = box.second
        }
        // stsd: version/flags(4) + entry_count(4), then sample entries.
        val entryHeader = r.read(start + 8, 8)
        if (entryHeader.size < 8) return null
        val entryType = String(entryHeader, 4, 4, Charsets.ISO_8859_1)
        val entryStart = start + 8
        val audioEntry = r.read(entryStart + 8, 28)
        if (audioEntry.size < 28) return null
        val channels = audioEntry.be16(16)
        val sampleSize = audioEntry.be16(18)
        val rate1616 = audioEntry.be32(24) ushr 16
        return when (entryType) {
            "alac" -> {
                // Nested 'alac' box holds ALACSpecificConfig with the true bit depth and 32-bit sample rate.
                val cfgStart = entryStart + 8 + 28
                val cfg = r.read(cfgStart, 8 + 4 + 24)
                if (cfg.size >= 36 && String(cfg, 4, 4, Charsets.ISO_8859_1) == "alac") {
                    val c = cfg.copyOfRange(12, 36)
                    StreamInfo(AudioFormat.ALAC, c.be32(20).toInt(), c[5].u(), c[9].u(), mdhdDuration)
                } else StreamInfo(AudioFormat.ALAC, rate1616.toInt(), sampleSize, channels, mdhdDuration)
            }
            "mp4a" -> StreamInfo(AudioFormat.AAC, rate1616.toInt(), null, channels, mdhdDuration)
            else -> null
        }
    }

    /** Returns content (start, end) of the first child box named [name] within [start, end). */
    private fun findBox(r: ByteReader, start: Long, end: Long, name: String): Pair<Long, Long>? {
        var pos = start
        var guard = 0
        while (pos + 8 <= end && guard++ < 4096) {
            val h = r.read(pos, 16)
            if (h.size < 8) return null
            var size = h.be32(0)
            var header = 8L
            if (size == 1L && h.size >= 16) { size = h.be64(8); header = 16 }
            if (size == 0L) size = end - pos
            if (size < header) return null
            if (String(h, 4, 4, Charsets.ISO_8859_1) == name) return (pos + header) to (pos + size)
            pos += size
        }
        return null
    }

    private fun extended80ToDouble(b: ByteArray): Double {
        val exponent = ((b[0].u() and 0x7F) shl 8) or b[1].u()
        var mantissa = 0L
        for (i in 2 until 10) mantissa = (mantissa shl 8) or b[i].u().toLong()
        if (exponent == 0 && mantissa == 0L) return 0.0
        val m = java.lang.Long.toUnsignedString(mantissa).toDouble()
        return m * Math.pow(2.0, (exponent - 16383 - 63).toDouble())
    }

    private fun Byte.u() = toInt() and 0xFF
    private fun ByteArray.le16(o: Int) = this[o].u() or (this[o + 1].u() shl 8)
    private fun ByteArray.le32(o: Int): Long = (this[o].u().toLong()) or (this[o + 1].u().toLong() shl 8) or
        (this[o + 2].u().toLong() shl 16) or (this[o + 3].u().toLong() shl 24)
    private fun ByteArray.le64(o: Int): Long = le32(o) or (le32(o + 4) shl 32)
    private fun ByteArray.be16(o: Int) = (this[o].u() shl 8) or this[o + 1].u()
    private fun ByteArray.be32(o: Int): Long = (this[o].u().toLong() shl 24) or (this[o + 1].u().toLong() shl 16) or
        (this[o + 2].u().toLong() shl 8) or this[o + 3].u().toLong()
    private fun ByteArray.be64(o: Int): Long = (be32(o) shl 32) or be32(o + 4)
}
