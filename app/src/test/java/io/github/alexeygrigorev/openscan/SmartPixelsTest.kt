package io.github.alexeygrigorev.openscan

import io.github.alexeygrigorev.openscan.scan.FilterPixels.argb
import io.github.alexeygrigorev.openscan.scan.FilterPixels.blue
import io.github.alexeygrigorev.openscan.scan.FilterPixels.green
import io.github.alexeygrigorev.openscan.scan.FilterPixels.red
import io.github.alexeygrigorev.openscan.scan.SmartPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class SmartPixelsTest {

    private val w = 300
    private val h = 400

    /** Gray paper with 3 px dark text lines every 20 px. */
    private fun textPage(paper: Int = 230, lastLine: Int = h - 40): IntArray =
        IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val ink = y in 40 until lastLine && (y - 40) % 20 < 3 && x in 30 until 270
            val v = if (ink) 40 else paper
            argb(255, v, v, v)
        }

    @Test
    fun `shadow on a text page is removed and the page goes clean gray`() {
        val px = textPage()
        // Hard shadow over the left half.
        for (i in px.indices) {
            if (i % w < 150) {
                val v = (red(px[i]) * 0.45f).toInt()
                px[i] = argb(255, v, v, v)
            }
        }
        val result = SmartPixels.process(px, w, h)
        assertEquals(SmartPixels.Kind.TEXT, result.kind)
        val out = result.pixels
        // Paper in the shadow and in the light both end up white.
        assertEquals(255, red(out[10 * w + 100]))
        assertEquals(255, red(out[10 * w + 250]))
        // Ink stays dark on both sides.
        assertTrue(red(out[40 * w + 100]) < 60)
        assertTrue(red(out[40 * w + 250]) < 60)
        // Gray output: channels equal.
        val p = out[40 * w + 100]
        assertEquals(red(p), green(p))
        assertEquals(red(p), blue(p))
    }

    @Test
    fun `a blue stamp keeps its colour on white paper`() {
        val px = textPage(paper = 0, lastLine = 200)
        for (i in px.indices) {
            val x = i % w
            val y = i / w
            val ink = red(px[i]) == 40
            val ring = kotlin.math.abs(hypot((x - 200).toDouble(), (y - 300).toDouble()) - 50) < 2.5
            px[i] = when {
                ring -> argb(255, 30, 60, 170)
                ink -> argb(255, 40, 40, 40)
                else -> argb(255, 240, 236, 228) // warm paper
            }
        }
        val result = SmartPixels.process(px, w, h)
        assertEquals(SmartPixels.Kind.COLOR, result.kind)
        val stamp = result.pixels[300 * w + 150]
        assertTrue("stamp stays blue", blue(stamp) > red(stamp) + 100)
        val paper = result.pixels[10 * w + 10]
        assertEquals(255, red(paper))
        assertEquals(255, green(paper))
        assertEquals(255, blue(paper))
    }

    @Test
    fun `a picture is detected and not flattened`() {
        val px = IntArray(w * h) { i ->
            val x = (i % w).toFloat() / (w - 1)
            argb(255, (x * 220 + 20).toInt(), 100, ((1 - x) * 220 + 20).toInt())
        }
        val result = SmartPixels.process(px, w, h)
        assertEquals(SmartPixels.Kind.PHOTO, result.kind)
        // Left still blue-ish, right still red-ish.
        val left = result.pixels[200 * w + 5]
        val right = result.pixels[200 * w + w - 5]
        assertTrue(blue(left) > red(left))
        assertTrue(red(right) > blue(right))
    }

    @Test
    fun `tiny and odd sizes do not crash and keep the size`() {
        for ((tw, th) in listOf(1 to 1, 3 to 7, 801 to 5)) {
            val px = IntArray(tw * th) { argb(255, 200, 190, 180) }
            assertEquals(tw * th, SmartPixels.apply(px, tw, th).size)
        }
    }

    @Test
    fun `closing removes thin ink from the paper estimate`() {
        val gray = IntArray(50 * 50) { i -> if ((i / 50) == 25) 20 else 220 }
        val paper = SmartPixels.paperEstimate(gray, 50, 50)
        assertTrue(paper[25 * 50 + 25] > 200f)
    }
}
