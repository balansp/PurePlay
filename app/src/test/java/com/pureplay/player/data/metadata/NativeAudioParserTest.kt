package com.pureplay.player.data.metadata

import com.pureplay.player.domain.model.AudioFormat
import com.pureplay.player.domain.model.Track
import com.pureplay.player.ui.components.AudioLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NativeAudioParserTest {

    companion object {
        /** Minimal FLAC: "fLaC" + STREAMINFO (last block). */
        fun flac(sampleRate: Int, channels: Int, bits: Int, totalSamples: Long, id3: Boolean = false): ByteArray {
            val out = ByteArrayOutputStream()
            if (id3) { out.write("ID3".toByteArray()); out.write(byteArrayOf(4, 0, 0, 0, 0, 0, 10)); out.write(ByteArray(10)) }
            out.write("fLaC".toByteArray())
            out.write(byteArrayOf(0x80.toByte(), 0, 0, 34))
            val si = ByteArray(34)
            si[0] = 0x10; si[2] = 0x10 // block sizes (irrelevant)
            si[10] = (sampleRate shr 12).toByte()
            si[11] = (sampleRate shr 4).toByte()
            si[12] = (((sampleRate and 0xF) shl 4) or ((channels - 1) shl 1) or ((bits - 1) shr 4)).toByte()
            si[13] = ((((bits - 1) and 0xF) shl 4) or ((totalSamples shr 32).toInt() and 0xF)).toByte()
            si[14] = (totalSamples shr 24).toByte(); si[15] = (totalSamples shr 16).toByte()
            si[16] = (totalSamples shr 8).toByte(); si[17] = totalSamples.toByte()
            out.write(si)
            out.write(ByteArray(64)) // audio frames (never decoded)
            return out.toByteArray()
        }

        fun wav(sampleRate: Int, channels: Int, bits: Int, dataBytes: Int): ByteArray {
            val b = ByteBuffer.allocate(44 + 12 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + 12 + dataBytes).put("WAVE".toByteArray())
            b.put("LIST".toByteArray()).putInt(4).put("INFO".toByteArray()) // extra chunk before fmt
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(sampleRate)
                .putInt(sampleRate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
            b.put("data".toByteArray()).putInt(dataBytes)
            return b.array()
        }

        fun dsf(sampleRate: Int, channels: Int, samples: Long): ByteArray {
            val b = ByteBuffer.allocate(28 + 52 + 12).order(ByteOrder.LITTLE_ENDIAN)
            b.put("DSD ".toByteArray()).putLong(28).putLong(92).putLong(0)
            b.put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(2).putInt(channels).putInt(sampleRate).putInt(1).putLong(samples).putInt(4096).putInt(0)
            b.put("data".toByteArray()).putLong(12)
            return b.array()
        }

        fun aiff(sampleRate: Int, channels: Int, bits: Int, frames: Int): ByteArray {
            val b = ByteBuffer.allocate(12 + 8 + 18).order(ByteOrder.BIG_ENDIAN)
            b.put("FORM".toByteArray()).putInt(4 + 26).put("AIFF".toByteArray())
            b.put("COMM".toByteArray()).putInt(18).putShort(channels.toShort()).putInt(frames).putShort(bits.toShort())
            // 80-bit extended sample rate.
            val exp = 16383 + 31 - Integer.numberOfLeadingZeros(sampleRate)
            val mantissa = sampleRate.toLong() shl (63 - (31 - Integer.numberOfLeadingZeros(sampleRate)))
            b.putShort(exp.toShort()).putLong(mantissa)
            return b.array()
        }

        /** Minimal M4A with moov/trak/mdia/{mdhd,minf/stbl/stsd/alac(+alac config)}. */
        fun alacM4a(sampleRate: Int, bits: Int, channels: Int, durationSamples: Long): ByteArray {
            fun box(type: String, vararg payload: ByteArray): ByteArray {
                val body = payload.fold(ByteArray(0)) { a, p -> a + p }
                return ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray()).put(body).array()
            }
            val cfg = ByteBuffer.allocate(4 + 24).putInt(0).putInt(4096).put(0).put(bits.toByte()).put(40).put(10).put(14)
                .put(channels.toByte()).putShort(255).putInt(0).putInt(0).putInt(sampleRate).array()
            val entry = ByteBuffer.allocate(28).put(ByteArray(6)).putShort(1).put(ByteArray(8)).putShort(channels.toShort())
                .putShort(bits.toShort()).putShort(0).putShort(0).putInt(minOf(sampleRate, 65535) shl 16).array()
            val alac = box("alac", entry, box("alac", cfg))
            val stsd = box("stsd", ByteBuffer.allocate(8).putInt(0).putInt(1).array(), alac)
            val mdhd = box("mdhd", ByteBuffer.allocate(24).putInt(0).putInt(0).putInt(0).putInt(sampleRate).putInt(durationSamples.toInt()).putInt(0).array())
            val moov = box("moov", box("trak", box("mdia", mdhd, box("minf", box("stbl", stsd)))))
            return box("ftyp", "M4A ".toByteArray()) + moov
        }
    }

    @Test
    fun `flac streaminfo gives exact technical values`() {
        val info = NativeAudioParser.parse("a.flac", ArrayByteReader(flac(44_100, 2, 16, 44_100L * 360)))!!
        assertEquals(StreamInfo(AudioFormat.FLAC, 44_100, 16, 2, 360_000), info)
        val hi = NativeAudioParser.parse("b.flac", ArrayByteReader(flac(192_000, 2, 24, 192_000L * 10, id3 = true)))!!
        assertEquals(192_000, hi.sampleRateHz); assertEquals(24, hi.bitDepth); assertEquals(10_000L, hi.durationMs)
    }

    @Test
    fun `wav fmt chunk is found after other chunks`() {
        val info = NativeAudioParser.parse("a.wav", ArrayByteReader(wav(96_000, 2, 24, 96_000 * 6)))!!
        assertEquals(96_000, info.sampleRateHz); assertEquals(24, info.bitDepth); assertEquals(2, info.channels); assertEquals(1_000L, info.durationMs)
    }

    @Test
    fun `dsf header gives dsd rate`() {
        val info = NativeAudioParser.parse("a.dsf", ArrayByteReader(dsf(2_822_400, 2, 2_822_400L * 5)))!!
        assertEquals(2_822_400, info.sampleRateHz); assertEquals(5_000L, info.durationMs)
        val t = Track("1", "u", "a.dsf", emptyList(), "a", format = AudioFormat.DSF, sampleRateHz = info.sampleRateHz)
        assertEquals("DSD64 · 2.8224 MHz", AudioLabels.qualityLine(t))
    }

    @Test
    fun `aiff comm chunk with extended sample rate`() {
        val info = NativeAudioParser.parse("a.aiff", ArrayByteReader(aiff(48_000, 2, 24, 48_000 * 3)))!!
        assertEquals(48_000, info.sampleRateHz); assertEquals(24, info.bitDepth); assertEquals(3_000L, info.durationMs)
    }

    @Test
    fun `alac config gives true rate above 65535 and bit depth`() {
        val info = NativeAudioParser.parse("a.m4a", ArrayByteReader(alacM4a(96_000, 24, 2, 96_000L * 4)))!!
        assertEquals(AudioFormat.ALAC, info.format)
        assertEquals(96_000, info.sampleRateHz); assertEquals(24, info.bitDepth); assertEquals(2, info.channels); assertEquals(4_000L, info.durationMs)
    }

    @Test
    fun `garbage and truncated files return null rather than invented values`() {
        assertNull(NativeAudioParser.parse("a.flac", ArrayByteReader("not a flac file".toByteArray())))
        assertNull(NativeAudioParser.parse("a.wav", ArrayByteReader(ByteArray(5))))
        assertNull(NativeAudioParser.parse("a.m4a", ArrayByteReader(ByteArray(64))))
        assertNull(NativeAudioParser.parse("a.mp3", ArrayByteReader(ByteArray(64))))
        assertNull(NativeAudioParser.parse("a.flac", ArrayByteReader(flac(44_100, 2, 16, 1).copyOf(20))))
    }

    @Test
    fun `quality line shows only known values`() {
        val base = Track("1", "u", "Pachai Nirame.flac", emptyList(), "Pachai Nirame", format = AudioFormat.FLAC)
        assertEquals("FLAC · 16-bit / 44.1 kHz", AudioLabels.qualityLine(base.copy(bitDepth = 16, sampleRateHz = 44_100)))
        assertEquals("FLAC · 24-bit / 192 kHz", AudioLabels.qualityLine(base.copy(bitDepth = 24, sampleRateHz = 192_000)))
        assertEquals("FLAC · 88.2 kHz", AudioLabels.qualityLine(base.copy(sampleRateHz = 88_200)))
        assertEquals("FLAC", AudioLabels.qualityLine(base))
        assertEquals("1:30", AudioLabels.time(90_000))
        assertEquals("1:02:03", AudioLabels.time(3_723_000))
        assertEquals("Kannalane", Track.titleFromFileName("01 Kannalane.flac"))
        assertEquals("Uyire Uyire", Track.titleFromFileName("02 - Uyire Uyire.flac"))
        assertEquals("1999", Track.titleFromFileName("1999.flac"))
    }
}
