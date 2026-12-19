package io.github.alexeygrigorev.openscan.scan

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * NyxScan Smart filter: pure ARGB kernels, no Android classes, like
 * [FilterPixels].
 *
 * 1. Paper estimate: on a copy at most [WORK_MAX_DIM] px, per channel, a
 *    morphological closing (max filter, then min filter) wipes out ink while
 *    keeping shadow edges where they are, then a small box blur.
 * 2. Division by that estimate, per channel: shadows, uneven light, glare
 *    falloff and paper tint all flatten to white; ink and stamps keep their
 *    own colour. Gain is capped so very dark corners don't explode into noise.
 * 3. A landscape page is taken for a screen photo and handed to
 *    [ScreenPixels]. Otherwise the page decides its own look:
 *    - [Kind.PHOTO]  the "paper" estimate itself changes colour across the
 *      page, so it is a picture: left exactly as shot.
 *    - [Kind.COLOR]  coloured ink (stamps, signatures, highlights): colour
 *      kept, paper white, ink deepened.
 *    - [Kind.TEXT]   everything else: clean grayscale, paper pure white.
 */
object SmartPixels {

    enum class Kind { TEXT, COLOR, PHOTO, SCREEN }

    /** Landscape pages are almost always a slide, TV or monitor: use [ScreenPixels]. */
    const val SCREEN_ASPECT = 1.25f

    fun looksLikeScreen(width: Int, height: Int): Boolean = width >= height * SCREEN_ASPECT

    const val WORK_MAX_DIM = 600
    const val PAPER_TARGET = 245f
    const val MAX_GAIN = 5f

    /** Spread of the paper tint across the page above which it is a photo. */
    const val PHOTO_TINT_SPREAD = 0.08f

    /** Share of coloured ink pixels above which colour is kept. */
    const val COLOR_INK_SHARE = 0.002f

    /** White point after division: lighter than this becomes white. */
    const val WHITE_POINT = 235f

    /** Ink deepening factor applied to darkness below [WHITE_POINT]. */
    const val INK_BOOST = 1.3f

    /** TEXT pages: lighter than this is set to pure white (kills grain). */
    const val TEXT_PAPER_CUT = 215

    class Result(val kind: Kind, val pixels: IntArray)

    fun apply(pixels: IntArray, width: Int, height: Int): IntArray =
        process(pixels, width, height).pixels

    fun process(pixels: IntArray, width: Int, height: Int): Result {
        require(width > 0 && height > 0 && pixels.size == width * height) {
            "pixels ${pixels.size} != ${width}x$height"
        }
        if (looksLikeScreen(width, height)) return Result(Kind.SCREEN, ScreenPixels.apply(pixels, width, height))
        val scale = min(1f, WORK_MAX_DIM.toFloat() / max(width, height))
        val sw = max(1, (width * scale).roundToInt())
        val sh = max(1, (height * scale).roundToInt())

        // Small per-channel copies.
        val small = Array(3) { c -> downscaleChannel(pixels, width, height, sw, sh, c) }
        val paper = Array(3) { c -> paperEstimate(small[c], sw, sh) }

        val kind = classify(small, paper, sw, sh)
        if (kind == Kind.PHOTO) return Result(kind, pixels.copyOf())

        val out = IntArray(pixels.size)
        val bg = FloatArray(3)
        val v = FloatArray(3)
        for (y in 0 until height) {
            val gy = (y + 0.5f) * sh / height - 0.5f
            for (x in 0 until width) {
                val gx = (x + 0.5f) * sw / width - 0.5f
                val p = pixels[y * width + x]
                for (c in 0 until 3) {
                    bg[c] = max(bilinear(paper[c], sw, sh, gx, gy), 1f)
                    val gain = min(PAPER_TARGET / bg[c], MAX_GAIN)
                    val raw = channel(p, c) * gain
                    v[c] = (255f - (WHITE_POINT - raw) * INK_BOOST).coerceIn(0f, 255f)
                }
                out[y * width + x] = if (kind == Kind.TEXT) {
                    var l = (0.299f * v[0] + 0.587f * v[1] + 0.114f * v[2]).roundToInt()
                    if (l >= TEXT_PAPER_CUT) l = 255
                    l = l.coerceIn(0, 255)
                    FilterPixels.argb(255, l, l, l)
                } else {
                    FilterPixels.argb(255, v[0].roundToInt(), v[1].roundToInt(), v[2].roundToInt())
                }
            }
        }
        return Result(kind, out)
    }

    /** Page type from the small copies (visible for tests). */
    fun classify(small: Array<IntArray>, paper: Array<FloatArray>, w: Int, h: Int): Kind {
        val n = w * h
        // 1. How much does the paper colour (tint, brightness removed) vary?
        val mean = FloatArray(3)
        val sq = FloatArray(3)
        for (i in 0 until n) {
            val l = (paper[0][i] + paper[1][i] + paper[2][i]) / 3f + 1f
            for (c in 0 until 3) {
                val t = paper[c][i] / l
                mean[c] += t
                sq[c] += t * t
            }
        }
        var spread = 0f
        for (c in 0 until 3) {
            val m = mean[c] / n
            spread = max(spread, sqrt(max(0f, sq[c] / n - m * m)))
        }
        if (spread > PHOTO_TINT_SPREAD) return Kind.PHOTO

        // 2. Coloured ink: normalise, smooth 3x3 (noise), count dark saturated pixels.
        val norm = Array(3) { c ->
            FloatArray(n) { i -> min(255f, small[c][i] * min(PAPER_TARGET / max(paper[c][i], 1f), MAX_GAIN)) }
        }
        var colored = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0f; var g = 0f; var b = 0f; var k = 0
                for (dy in -1..1) {
                    val yy = y + dy
                    if (yy !in 0 until h) continue
                    for (dx in -1..1) {
                        val xx = x + dx
                        if (xx !in 0 until w) continue
                        val j = yy * w + xx
                        r += norm[0][j]; g += norm[1][j]; b += norm[2][j]; k++
                    }
                }
                r /= k; g /= k; b /= k
                val lum = (r + g + b) / 3f
                val hi = max(r, max(g, b))
                val lo = min(r, min(g, b))
                val sat = if (hi <= 0f) 0f else (hi - lo) / hi * 255f
                if (lum < 170f && sat > 90f) colored++
            }
        }
        return if (colored.toFloat() / n > COLOR_INK_SHARE) Kind.COLOR else Kind.TEXT
    }

    /** Closing (max then min) removes ink; a small blur smooths the result. */
    fun paperEstimate(gray: IntArray, w: Int, h: Int): FloatArray {
        val r = max(3, min(w, h) / 60)
        val closed = minFilter(maxFilter(gray, w, h, r), w, h, r)
        val blurred = FilterPixels.boxBlur(closed, w, h, max(4, min(w, h) / 120))
        return FloatArray(blurred.size) { blurred[it].toFloat() }
    }

    fun maxFilter(src: IntArray, w: Int, h: Int, r: Int): IntArray = rankFilter(src, w, h, r, true)
    fun minFilter(src: IntArray, w: Int, h: Int, r: Int): IntArray = rankFilter(src, w, h, r, false)

    /** Separable square max/min filter (border clamped to the image). */
    private fun rankFilter(src: IntArray, w: Int, h: Int, r: Int, isMax: Boolean): IntArray {
        val tmp = IntArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var best = if (isMax) 0 else 255
                for (xx in max(0, x - r)..min(w - 1, x + r)) {
                    val v = src[y * w + xx]
                    best = if (isMax) max(best, v) else min(best, v)
                }
                tmp[y * w + x] = best
            }
        }
        val out = IntArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var best = if (isMax) 0 else 255
                for (yy in max(0, y - r)..min(h - 1, y + r)) {
                    val v = tmp[yy * w + x]
                    best = if (isMax) max(best, v) else min(best, v)
                }
                out[y * w + x] = best
            }
        }
        return out
    }

    /** Box-average downscale of one channel (0 = red, 1 = green, 2 = blue). */
    fun downscaleChannel(pixels: IntArray, w: Int, h: Int, sw: Int, sh: Int, c: Int): IntArray {
        val out = IntArray(sw * sh)
        for (sy in 0 until sh) {
            val y0 = sy * h / sh
            val y1 = min(h, max(y0 + 1, (sy + 1) * h / sh))
            for (sx in 0 until sw) {
                val x0 = sx * w / sw
                val x1 = min(w, max(x0 + 1, (sx + 1) * w / sw))
                var sum = 0
                var n = 0
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        sum += channel(pixels[y * w + x], c)
                        n++
                    }
                }
                out[sy * sw + sx] = if (n == 0) 0 else sum / n
            }
        }
        return out
    }

    private fun channel(argb: Int, c: Int): Int = when (c) {
        0 -> FilterPixels.red(argb)
        1 -> FilterPixels.green(argb)
        else -> FilterPixels.blue(argb)
    }

    private fun bilinear(field: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val top = field[y0 * w + x0] * (1 - fx) + field[y0 * w + x1] * fx
        val bottom = field[y1 * w + x0] * (1 - fx) + field[y1 * w + x1] * fx
        return top * (1 - fy) + bottom * fy
    }
}
