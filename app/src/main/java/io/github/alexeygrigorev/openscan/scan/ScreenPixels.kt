package io.github.alexeygrigorev.openscan.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * NyxScan SCREEN filter, for photos of a projected slide, a TV or a monitor.
 * Pure ARGB kernels like [FilterPixels]; the Python twin used to tune it on
 * real conference photos lives in docs/screen-filter.md.
 *
 * 1. Light: on a small copy, the slide's own background (bright, fairly
 *    neutral pixels) is fitted with a smooth cubic surface per channel,
 *    dropping darker outliers (text, boxes) a few times. Dividing by it
 *    removes the projector hot spot, dark corners and the blue/yellow cast
 *    in one go, while big coloured panels keep their colour (they are not
 *    part of the fit). Dark slides (little bright background) only get a
 *    white balance from their brightest pixels.
 * 2. A 3x3 blur first takes the edge off moiré and sensor noise.
 * 3. Levels (black point capped so colours don't go muddy), a slight curve,
 *    +20% colour, near-white neutral areas to pure white, then a luminance
 *    unsharp mask so text is crisp.
 */
object ScreenPixels {

    const val FIT_MAX_DIM = 400
    const val FIT_SAMPLES = 6000
    const val BACKGROUND_MIN_SHARE = 0.15f
    const val PAPER = 250f
    /** Washed-out projections need a strong black point to make text dark. */
    const val MAX_BLACK_POINT = 110f
    const val CAST_CAP = 1.3f
    const val GREY_SATURATION = 0.4f
    const val DARK_SLIDE_LUM = 90.0
    const val GAMMA = 1.05
    const val SATURATION = 1.2f
    const val SHARPEN = 0.9f

    /** Monomials x^i y^j, i + j <= 3: 10 terms. */
    private val POWERS = buildList { for (i in 0..3) for (j in 0..(3 - i)) add(i to j) }

    fun apply(pixels: IntArray, width: Int, height: Int): IntArray {
        require(width > 0 && height > 0 && pixels.size == width * height)
        val n = pixels.size

        // --- small copy and background mask
        val scale = min(1f, FIT_MAX_DIM.toFloat() / max(width, height))
        val sw = max(1, (width * scale).roundToInt())
        val sh = max(1, (height * scale).roundToInt())
        val small = Array(3) { c -> SmartPixels.downscaleChannel(pixels, width, height, sw, sh, c) }
        val sn = sw * sh
        val sLum = FloatArray(sn) { (small[0][it] + small[1][it] + small[2][it]) / 3f }
        // Background = the slide's own dominant bright colour. No saturation
        // limit: a projector can make white look strongly blue. Its tint is the
        // median chroma (colour over brightness) of the brightest 40%; pixels
        // at least as bright as the 40th percentile with that tint are background.
        val p60 = percentile(sLum, 0.60f)
        val p40 = percentile(sLum, 0.40f)
        fun chroma(c: Int, i: Int) = small[c][i] / max(sLum[i], 1f)
        val brightIdx = (0 until sn).filter { sLum[it] >= p60 }
        val ref = FloatArray(3) { c -> percentile(FloatArray(brightIdx.size) { chroma(c, brightIdx[it]) }, 0.5f) }
        val mask = BooleanArray(sn) { i ->
            sLum[i] >= p40 && (0 until 3).all { c -> kotlin.math.abs(chroma(c, i) - ref[c]) < 0.12f }
        }
        val share = mask.count { it }.toFloat() / sn
        // A dark slide (navy background, light text) keeps its dark background.
        var maskLumSum = 0.0
        for (i in 0 until sn) if (mask[i]) maskLumSum += sLum[i]
        val backgroundIsLight = share > 0 && maskLumSum / mask.count { it } >= DARK_SLIDE_LUM

        // --- 3x3 blur (moiré / noise), per channel
        // (blurred channels are then corrected in place: `out` is `ch`.)
        val ch = Array(3) { c ->
            boxBlurF(FloatArray(n) { channelOf(pixels[it], c).toFloat() }, width, height, 1)
        }
        val out = ch
        if (share > BACKGROUND_MIN_SHARE && backgroundIsLight) {
            val coef = Array(3) { c -> fitSurface(small[c], mask, sw, sh) }
            val xs = FloatArray(width) { if (width > 1) it * 2f / (width - 1) - 1f else 0f }
            val terms = FloatArray(POWERS.size)
            val bg = FloatArray(3)
            for (y in 0 until height) {
                val yy = if (height > 1) y * 2f / (height - 1) - 1f else 0f
                for (x in 0 until width) {
                    fillTerms(xs[x], yy, terms)
                    val i = y * width + x
                    for (c in 0 until 3) {
                        var b = 0f
                        for (k in terms.indices) b += terms[k] * coef[c][k]
                        bg[c] = max(b, 20f)
                    }
                    // Light: divide by the background brightness. Tint: divide
                    // by its colour, but at most CAST_CAP apart, because a
                    // clipped (maxed-out) channel hides how strong the cast
                    // really is and full correction would turn grey text orange.
                    val bgl = max((bg[0] + bg[1] + bg[2]) / 3f, 20f)
                    for (c in 0 until 3) {
                        val cast = (bg[c] / bgl).coerceIn(1f / CAST_CAP, CAST_CAP)
                        out[c][i] = out[c][i] / bgl / cast * PAPER
                    }
                }
            }
        } else {
            for (c in 0 until 3) {
                val wb = max(1f, percentile(out[c], 0.99f))
                for (i in 0 until n) out[c][i] = out[c][i] / wb * PAPER
            }
        }

        // --- levels, curve, colour, white paper
        val lum = FloatArray(n) { (out[0][it] + out[1][it] + out[2][it]) / 3f }
        val black = min(percentile(lum, 0.01f), MAX_BLACK_POINT)
        val span = max(1f, PAPER - black)
        val v = FloatArray(3)
        for (i in 0 until n) {
            for (c in 0 until 3) {
                val t = ((out[c][i] - black) / span).coerceIn(0f, 1f)
                v[c] = (255.0 * t.toDouble().pow(GAMMA)).toFloat()
            }
            // Colour: nearly-grey pixels (text that caught a tint) go greyer,
            // real colours get the full boost.
            val l = (v[0] + v[1] + v[2]) / 3f
            val vHi = max(v[0], max(v[1], v[2]))
            val vLo = min(v[0], min(v[1], v[2]))
            val vSat = if (vHi <= 0f) 0f else (vHi - vLo) / vHi
            val k = GREY_SATURATION + (SATURATION - GREY_SATURATION) * ((vSat - 0.12f) / 0.23f).coerceIn(0f, 1f)
            for (c in 0 until 3) v[c] = (l + (v[c] - l) * k).coerceIn(0f, 255f)
            val hi = max(v[0], max(v[1], v[2]))
            val lo = min(v[0], min(v[1], v[2]))
            val sat = if (hi <= 0f) 0f else (hi - lo) / hi
            val l2 = (v[0] + v[1] + v[2]) / 3f
            val m = ((l2 - 215f) / 25f).coerceIn(0f, 1f) * ((0.12f - sat) / 0.06f).coerceIn(0f, 1f)
            for (c in 0 until 3) out[c][i] = v[c] * (1 - m) + 255f * m
            lum[i] = (out[0][i] + out[1][i] + out[2][i]) / 3f
        }

        // --- luminance unsharp mask (5x5 box)
        val blurred = boxBlurF(lum, width, height, 2)
        return IntArray(n) { i ->
            val d = SHARPEN * (lum[i] - blurred[i])
            FilterPixels.argb(
                255,
                (out[0][i] + d).roundToInt().coerceIn(0, 255),
                (out[1][i] + d).roundToInt().coerceIn(0, 255),
                (out[2][i] + d).roundToInt().coerceIn(0, 255),
            )
        }
    }

    private fun fillTerms(x: Float, y: Float, into: FloatArray) {
        for ((k, p) in POWERS.withIndex()) into[k] = ipow(x, p.first) * ipow(y, p.second)
    }

    private fun ipow(v: Float, e: Int): Float {
        var r = 1f
        repeat(e) { r *= v }
        return r
    }

    /**
     * Least-squares cubic surface through the masked background pixels of one
     * channel; 4 rounds, each dropping pixels more than 12 below the fit.
     */
    fun fitSurface(channel: IntArray, mask: BooleanArray, w: Int, h: Int): FloatArray {
        val idx = ArrayList<Int>()
        for (i in mask.indices) if (mask[i]) idx.add(i)
        val step = max(1, idx.size / FIT_SAMPLES)
        val pts = idx.filterIndexed { k, _ -> k % step == 0 }
        val m = POWERS.size
        val rows = Array(pts.size) { FloatArray(m) }
        val vals = FloatArray(pts.size)
        for ((k, i) in pts.withIndex()) {
            val x = if (w > 1) (i % w) * 2f / (w - 1) - 1f else 0f
            val y = if (h > 1) (i / w) * 2f / (h - 1) - 1f else 0f
            fillTerms(x, y, rows[k])
            vals[k] = channel[i].toFloat()
        }
        val keep = BooleanArray(pts.size) { true }
        var coef = FloatArray(m).also { it[0] = 200f }
        repeat(4) {
            val ata = Array(m) { DoubleArray(m) }
            val atb = DoubleArray(m)
            var used = 0
            for (k in pts.indices) {
                if (!keep[k]) continue
                used++
                val row = rows[k]
                for (a in 0 until m) {
                    atb[a] += row[a].toDouble() * vals[k]
                    for (c in 0 until m) ata[a][c] += row[a].toDouble() * row[c]
                }
            }
            if (used < m * 3) return coef
            coef = solve(ata, atb) ?: return coef
            for (k in pts.indices) {
                var fit = 0f
                for (a in 0 until m) fit += rows[k][a] * coef[a]
                keep[k] = vals[k] > fit - 12f
            }
        }
        return coef
    }

    /** Gaussian elimination with partial pivoting; null if singular. */
    private fun solve(a: Array<DoubleArray>, b: DoubleArray): FloatArray? {
        val n = b.size
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            if (abs(a[piv][col]) < 1e-9) return null
            val tr = a[col]; a[col] = a[piv]; a[piv] = tr
            val tb = b[col]; b[col] = b[piv]; b[piv] = tb
            for (r in col + 1 until n) {
                val f = a[r][col] / a[col][col]
                for (c in col until n) a[r][c] -= f * a[col][c]
                b[r] -= f * b[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = b[r]
            for (c in r + 1 until n) s -= a[r][c] * x[c]
            x[r] = s / a[r][r]
        }
        return FloatArray(n) { x[it].toFloat() }
    }

    /** Value at fraction [q] of the sorted samples (strided, at most ~20k). */
    private fun percentile(values: FloatArray, q: Float): Float {
        if (values.isEmpty()) return 0f
        val stride = max(1, values.size / 20000)
        val s = FloatArray((values.size + stride - 1) / stride) { values[it * stride] }
        s.sort()
        return s[((s.size - 1) * q).roundToInt().coerceIn(0, s.size - 1)]
    }

    private fun channelOf(argb: Int, c: Int): Int = when (c) {
        0 -> FilterPixels.red(argb)
        1 -> FilterPixels.green(argb)
        else -> FilterPixels.blue(argb)
    }

    /** Separable running-sum box blur with clamped edges; O(n) in the radius. */
    fun boxBlurF(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val win = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (k in -r..r) sum += src[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / win
                sum += src[row + (x + r + 1).coerceAtMost(w - 1)] - src[row + (x - r).coerceAtLeast(0)]
            }
        }
        val out = FloatArray(src.size)
        for (x in 0 until w) {
            var sum = 0f
            for (k in -r..r) sum += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / win
                sum += tmp[(y + r + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - r).coerceAtLeast(0) * w + x]
            }
        }
        return out
    }
}
