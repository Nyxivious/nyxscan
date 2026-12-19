package io.github.alexeygrigorev.openscan

import io.github.alexeygrigorev.openscan.scan.FilterPixels.argb
import io.github.alexeygrigorev.openscan.scan.FilterPixels.blue
import io.github.alexeygrigorev.openscan.scan.FilterPixels.green
import io.github.alexeygrigorev.openscan.scan.FilterPixels.red
import io.github.alexeygrigorev.openscan.scan.ScreenPixels
import io.github.alexeygrigorev.openscan.scan.SmartPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPixelsTest {

    private val w = 320
    private val h = 180

    private fun lum(p: Int) = (red(p) + green(p) + blue(p)) / 3

    /** Bluish projected slide, dark corners, text lines and a big red panel. */
    private fun projectedSlide(): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val dx = (x - w / 2f) / (w / 2f)
        val dy = (y - h / 2f) / (h / 2f)
        val vig = 1f - 0.35f * (dx * dx + dy * dy) / 2f
        val text = y in 30 until 150 && (y - 30) % 16 < 3 && x in 20 until 150
        val panel = y in 40 until 140 && x in 190 until 290
        val (r, g, b) = when {
            text -> Triple(40, 40, 40)
            panel -> Triple(200, 60, 50)
            else -> Triple(200, 215, 245) // blue cast
        }
        argb(255, (r * vig).toInt(), (g * vig).toInt(), (b * vig).toInt())
    }

    @Test
    fun `slide background turns white everywhere, blue cast and dark corners gone`() {
        val out = ScreenPixels.apply(projectedSlide(), w, h)
        for (p in listOf(out[2 * w + 2], out[90 * w + 170], out[170 * w + 310])) {
            assertTrue("background white, got ${red(p)},${green(p)},${blue(p)}", lum(p) > 235)
            assertTrue("no blue cast", kotlin.math.abs(red(p) - blue(p)) < 15)
        }
    }

    @Test
    fun `a big coloured panel keeps its colour and text stays dark`() {
        val out = ScreenPixels.apply(projectedSlide(), w, h)
        val panel = out[90 * w + 240]
        assertTrue("panel stays red", red(panel) > green(panel) + 80 && red(panel) > blue(panel) + 80)
        val text = out[31 * w + 60]
        assertTrue("text dark", lum(text) < 90)
    }

    @Test
    fun `a dark slide keeps its dark background`() {
        val px = IntArray(w * h) { i ->
            val y = i / w
            val x = i % w
            if (y in 30 until 150 && (y - 30) % 16 < 2 && x in 20 until 300) argb(255, 240, 240, 240)
            else argb(255, 20, 25, 60)
        }
        val out = ScreenPixels.apply(px, w, h)
        assertTrue("background stays dark", lum(out[10 * w + 10]) < 90)
        assertTrue("text stays bright", lum(out[30 * w + 100]) > 200)
    }

    @Test
    fun `smart hands landscape shots to the screen filter`() {
        val result = SmartPixels.process(projectedSlide(), w, h)
        assertEquals(SmartPixels.Kind.SCREEN, result.kind)
    }

    @Test
    fun `odd sizes do not crash and keep the size`() {
        for ((tw, th) in listOf(1 to 1, 2 to 7, 801 to 5, 40 to 40)) {
            val px = IntArray(tw * th) { argb(255, 180, 190, 210) }
            assertEquals(tw * th, ScreenPixels.apply(px, tw, th).size)
        }
    }

    @Test
    fun `box blur keeps a flat image flat`() {
        val flat = FloatArray(30 * 20) { 100f }
        val out = ScreenPixels.boxBlurF(flat, 30, 20, 2)
        assertTrue(out.all { kotlin.math.abs(it - 100f) < 0.01f })
    }
}
