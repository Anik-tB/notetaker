package com.anik.notetaker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anik.notetaker.scan.ScanAdjustments
import com.anik.notetaker.scan.ScanEngine
import com.anik.notetaker.scan.ScanPreset
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class ScanEngineTest {

    private fun lum(px: Int): Float =
        0.299f * Color.red(px) + 0.587f * Color.green(px) + 0.114f * Color.blue(px)

    @Test
    fun lowLightNoisyDocumentTurnsCleanWhiteWithCrispInk() {
        val w = 640
        val h = 480
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rng = Random(42)
        val pixels = IntArray(w * h)
        // Warm dim low-light paper (~55 R, ~48 G, ~38 B) + heavy ISO grain
        for (i in pixels.indices) {
            val n = rng.nextInt(-10, 11)
            val r = (56 + n + rng.nextInt(-4, 5)).coerceIn(0, 255)
            val g = (48 + n + rng.nextInt(-4, 5)).coerceIn(0, 255)
            val b = (38 + n + rng.nextInt(-5, 6)).coerceIn(0, 255)
            pixels[i] = Color.rgb(r, g, b)
        }
        src.setPixels(pixels, 0, w, 0, 0, w, h)

        val c = Canvas(src)
        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 18, 16)
            strokeWidth = 5f
            style = Paint.Style.STROKE
        }
        c.drawLine(80f, 240f, 560f, 240f, inkPaint)

        val out = ScanEngine.enhance(src, ScanAdjustments(ScanPreset.MAGIC))

        // Paper away from ink should become pure neutral white with zero speckle
        val paperPx = out.getPixel(100, 100)
        assertTrue("Expected white paper in low light, got ${Color.red(paperPx)},${Color.green(paperPx)},${Color.blue(paperPx)}", lum(paperPx) >= 242f)

        // Ink stroke in low light should stay dark and crisp
        val inkPx = out.getPixel(300, 240)
        assertTrue("Expected crisp dark ink in low light, got lum=${lum(inkPx)}", lum(inkPx) <= 130f)

        src.recycle()
        if (out !== src) out.recycle()
    }

    @Test
    fun splitShadowAndHighLightGlareWithColors() {
        val w = 640
        val h = 480
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        // Left half: bright glare paper (252,250,248); Right half: cast shadow paper (82,86,96)
        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] = if (x < w / 2) Color.rgb(252, 250, 248) else Color.rgb(82, 86, 96)
            }
        }
        src.setPixels(pixels, 0, w, 0, 0, w, h)

        val c = Canvas(src)
        // Faint pencil in bright glare (left half)
        val faintPencil = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(225, 224, 222)
            strokeWidth = 4f
        }
        c.drawLine(60f, 200f, 260f, 200f, faintPencil)

        // Blue pen ink across shadow (right half)
        val bluePen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 36, 78)
            strokeWidth = 5f
        }
        c.drawLine(380f, 200f, 580f, 200f, bluePen)

        // Yellow highlighter stroke on left half
        val highlighter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(248, 240, 80)
            strokeWidth = 18f
        }
        c.drawLine(80f, 340f, 240f, 340f, highlighter)

        for (preset in ScanPreset.entries) {
            val out = ScanEngine.enhance(src, ScanAdjustments(preset))
            if (preset == ScanPreset.MAGIC) {
                val shadowPaper = out.getPixel(500, 100)
                val glarePaper = out.getPixel(120, 100)
                val glarePencil = out.getPixel(160, 200)
                val shadowBlue = out.getPixel(480, 200)
                val hlPx = out.getPixel(160, 340)

                assertTrue("Shadow paper should whiten: lum=${lum(shadowPaper)}", lum(shadowPaper) >= 242f)
                assertTrue("Glare paper should whiten: lum=${lum(glarePaper)}", lum(glarePaper) >= 245f)
                assertTrue("Faint pencil in glare should remain visible: lum=${lum(glarePencil)}", lum(glarePencil) <= 210f)
                assertTrue("Blue pen in shadow should stay blue: B=${Color.blue(shadowBlue)} R=${Color.red(shadowBlue)}", Color.blue(shadowBlue) > Color.red(shadowBlue) + 30)
                assertTrue("Yellow highlighter should keep yellow color: R=${Color.red(hlPx)} B=${Color.blue(hlPx)}", Color.red(hlPx) > Color.blue(hlPx) + 50)
            }
            if (out !== src) out.recycle()
        }
        src.recycle()
    }

    @Test
    fun documentQuadDetectionAndPerspectiveWarp() {
        val w = 640
        val h = 480
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(src)
        c.drawColor(Color.rgb(35, 30, 25))
        val paper = Path().apply {
            moveTo(110f, 70f)
            lineTo(540f, 90f)
            lineTo(570f, 410f)
            lineTo(90f, 400f)
            close()
        }
        c.drawPath(paper, Paint().apply { color = Color.rgb(240, 238, 234) })

        val quad = ScanEngine.detectDocumentQuad(src)
        assertTrue("Expected 4 corners", quad.size == 4)
        val warped = ScanEngine.applyGeometry(src, quad, 90, 800)
        assertTrue("Warped bitmap should be valid", warped.width > 100 && warped.height > 100)

        src.recycle()
        if (warped !== src) warped.recycle()
    }
}
