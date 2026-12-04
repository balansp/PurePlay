package com.pureplay.player.data.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class ArtworkJpegTest {

    private fun encode(w: Int, h: Int, format: Bitmap.CompressFormat): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(230, 180, 20)) }
        return ByteArrayOutputStream().also { b.compress(format, 95, it) }.toByteArray()
    }

    private fun bounds(b: ByteArray) = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        .also { BitmapFactory.decodeByteArray(b, 0, b.size, it) }

    @Test
    fun `large cover becomes a 500 px JPEG preserving aspect ratio`() {
        val out = MetadataExtractor.scaleToJpeg(encode(2000, 1000, Bitmap.CompressFormat.PNG), 500)!!
        val o = bounds(out)
        assertEquals(500, o.outWidth); assertEquals(250, o.outHeight)
        assertEquals("image/jpeg", o.outMimeType)
        assertTrue(out[0] == 0xFF.toByte() && out[1] == 0xD8.toByte())
    }

    @Test
    fun `small cover is not upscaled and corrupt data yields null`() {
        val o = bounds(MetadataExtractor.scaleToJpeg(encode(300, 300, Bitmap.CompressFormat.JPEG), 500)!!)
        assertEquals(300, o.outWidth)
        assertNull(MetadataExtractor.scaleToJpeg("not an image".toByteArray(), 500))
        assertNull(MetadataExtractor.scaleToJpeg(ByteArray(0), 500))
    }
}
