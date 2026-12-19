package io.github.alexeygrigorev.openscan.scan

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/**
 * NyxScan SCREEN mode: finds a projected slide, TV or monitor in a photo.
 * Tuned on real conference photos (docs/screen-filter.md).
 *
 * Stage 1: the screen is the big bright blob: threshold at 62% of the 97th
 * percentile brightness, close/open, largest contour, 4-corner fit.
 * Stage 2: on a projector screen the lit picture is brighter than the unlit
 * cloth around it: Otsu inside stage 1. Its quad replaces stage 1 only when it
 * is clearly smaller (≤ 92%) and clean (its blob fills its own quad 95–105%),
 * so a busy slide that fills the screen is never cut into.
 */
object ScreenDetector {

    private const val WORK = 800.0

    /** Canny edges of the current frame, for telling a slide from a plain wall. */
    private var edges: Mat? = null

    /** TL, TR, BR, BL in [src] pixel coordinates, or null. */
    @Synchronized
    fun detect(src: Bitmap): FloatArray? {
        if (!OpenCVLoader.initLocal()) return null
        val rgba = Mat()
        Utils.bitmapToMat(src, rgba)
        val scale = WORK / max(src.width, src.height)
        val small = Mat()
        Imgproc.resize(rgba, small, Size(src.width * scale, src.height * scale), 0.0, 0.0, Imgproc.INTER_AREA)
        rgba.release()
        val gray = Mat()
        Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGBA2GRAY)
        small.release()
        // Edges from a lightly smoothed copy keep slide text; the heavy blur
        // below is only for finding the bright blob.
        val fine = Mat()
        Imgproc.GaussianBlur(gray, fine, Size(0.0, 0.0), 1.0)
        edges = Mat().also { Imgproc.Canny(fine, it, 40.0, 120.0) }
        Imgproc.GaussianBlur(gray, gray, Size(0.0, 0.0), 3.0)
        try {
            // Stage 1: bright blobs at two levels (62% and 80% of the 97th
            // percentile). A bright stage light or wall can swallow the
            // screen at one level and not at the other; all blobs compete.
            val hi = percentile(gray, 0.97)
            val pool = ArrayList<MatOfPoint>()
            for (level in doubleArrayOf(0.62, 0.8)) {
                val m = Mat()
                Imgproc.threshold(gray, m, hi * level, 255.0, Imgproc.THRESH_BINARY)
                morph(m, 25, 9)
                val found = ArrayList<MatOfPoint>()
                val hier = Mat()
                Imgproc.findContours(m, found, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                hier.release()
                m.release()
                pool.addAll(found)
            }
            val best = pickScreenShaped(pool, gray.total().toDouble()) ?: return null
            val m1 = Mat.zeros(gray.size(), CvType.CV_8UC1)
            Imgproc.drawContours(m1, listOf(best), 0, org.opencv.core.Scalar(255.0), -1)
            val first = quadOfContour(best)
            if (first == null) {
                m1.release()
                return null
            }
            val (q1, a1) = first

            // Stage 2: Otsu over the pixels inside stage 1 only.
            val values = ArrayList<Int>()
            val gBytes = ByteArray(gray.total().toInt())
            gray.get(0, 0, gBytes)
            val mBytes = ByteArray(m1.total().toInt())
            m1.get(0, 0, mBytes)
            for (i in gBytes.indices) if (mBytes[i].toInt() != 0) values.add(gBytes[i].toInt() and 255)
            var result = q1
            if (values.size > 100) {
                val t2 = otsu(values)
                val m2 = Mat(gray.size(), CvType.CV_8UC1)
                val out = ByteArray(gBytes.size) { i ->
                    if (mBytes[i].toInt() != 0 && (gBytes[i].toInt() and 255) > t2) -1 else 0
                }
                m2.put(0, 0, out)
                morph(m2, 31, 9)
                val second = quadOf(m2)
                if (second != null) {
                    val (q2, a2, fill) = second.let { Triple(it.first, it.second, fillRatio(m2, it.first)) }
                    if (a2 <= 0.92 * a1 && a2 >= 0.3 * a1 && fill in 0.95..1.05) result = q2
                }
                m2.release()
            }
            m1.release()
            result = trimPlainBands(fine, result)
            return FloatArray(8) { (result[it] / scale).toFloat() }
        } finally {
            gray.release()
            fine.release()
            edges?.release()
            edges = null
        }
    }

    private fun morph(m: Mat, close: Int, open: Int) {
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_CLOSE, Mat.ones(close, close, CvType.CV_8U))
        Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, Mat.ones(open, open, CvType.CV_8U))
    }

    /** Largest blob → convex hull → 4 corners (TL, TR, BR, BL) and hull area. */
    private fun quadOf(mask: Mat): Pair<DoubleArray, Double>? {
        val contours = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(mask.clone(), contours, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        hier.release()
        val biggest = pickScreenShaped(contours, mask.total().toDouble()) ?: return null
        return quadOfContour(biggest)
    }

    /** Convex hull → 4 corners (TL, TR, BR, BL) and hull area. */
    private fun quadOfContour(biggest: MatOfPoint): Pair<DoubleArray, Double>? {
        val hullIdx = MatOfInt()
        Imgproc.convexHull(biggest, hullIdx)
        val pts = biggest.toArray()
        val hull = MatOfPoint2f(*hullIdx.toArray().map { pts[it] }.toTypedArray())
        val area = Imgproc.contourArea(hull)
        if (area < 400) return null
        var corners: Array<Point>? = null
        val peri = Imgproc.arcLength(hull, true)
        for (k in 0 until 15) {
            val eps = 0.01 + k * 0.005
            val approx = MatOfPoint2f()
            Imgproc.approxPolyDP(hull, approx, eps * peri, true)
            if (approx.total() == 4L) {
                corners = approx.toArray()
                break
            }
        }
        if (corners == null) {
            val box = Imgproc.minAreaRect(hull)
            corners = arrayOfNulls<Point>(4).also { box.points(it) }.requireNoNulls()
        }
        return order(corners) to area
    }

    /**
     * The largest blob shaped like a screen (landscape, long/short side
     * 1.15–2.6, at least 3% of the frame); else simply the largest blob.
     * Skips banners, light strips and lamps that are bright but not screens.
     */
    private fun pickScreenShaped(contours: List<MatOfPoint>, frameArea: Double): MatOfPoint? {
        val screenLike = contours.filter { c ->
            val area = Imgproc.contourArea(c)
            if (area < 0.03 * frameArea) return@filter false
            val rect = Imgproc.minAreaRect(MatOfPoint2f(*c.toArray()))
            val long = max(rect.size.width, rect.size.height)
            val short = kotlin.math.min(rect.size.width, rect.size.height)
            short > 0 && long / short in 1.15..2.6
        }
        val pool = screenLike.ifEmpty { contours }
        val e = edges ?: return pool.maxByOrNull { Imgproc.contourArea(it) }
        // A screen is a clean rectangle; a blob of screen + wall + floor
        // lights is ragged. Rectangularity (area over its tightest rotated
        // box) counts most, to the 6th power; text edges inside help a little
        // (faint projected text has few edges, floor tiles and flowers many).
        return pool.maxByOrNull { c ->
            val area = Imgproc.contourArea(c)
            val rect = Imgproc.minAreaRect(MatOfPoint2f(*c.toArray()))
            val rectangularity = area / (rect.size.width * rect.size.height).coerceAtLeast(1.0)
            val m = Mat.zeros(e.size(), CvType.CV_8UC1)
            Imgproc.drawContours(m, listOf(c), 0, org.opencv.core.Scalar(255.0), -1)
            val inside = Mat()
            org.opencv.core.Core.bitwise_and(e, m, inside)
            val density = org.opencv.core.Core.countNonZero(inside) / area.coerceAtLeast(1.0)
            m.release()
            inside.release()
            kotlin.math.sqrt(area) * rectangularity.pow(6) * (density + 0.05)
        }
    }

    /**
     * Stage 3: a projector leaves unlit cloth (and often the speaker) above or
     * below the picture. Straighten the quad, measure how much of each row
     * band holds text edges across the width (24 bins), and cut a plain band
     * of at least 8% off the top or bottom, keeping a 2% margin. A person or
     * a lamp covers only a few bins, so it does not count as slide.
     */
    fun trimPlainBands(gray: Mat, q: DoubleArray): DoubleArray {
        val w = max(hypot(q[2] - q[0], q[3] - q[1]), hypot(q[4] - q[6], q[5] - q[7])).toInt()
        val h = max(hypot(q[6] - q[0], q[7] - q[1]), hypot(q[4] - q[2], q[5] - q[3])).toInt()
        if (w < 40 || h < 40) return q
        val srcPts = MatOfPoint2f(Point(q[0], q[1]), Point(q[2], q[3]), Point(q[4], q[5]), Point(q[6], q[7]))
        val dstPts = MatOfPoint2f(Point(0.0, 0.0), Point(w.toDouble(), 0.0), Point(w.toDouble(), h.toDouble()), Point(0.0, h.toDouble()))
        val m = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val flat = Mat()
        Imgproc.warpPerspective(gray, flat, m, Size(w.toDouble(), h.toDouble()))
        val e = Mat()
        Imgproc.Canny(flat, e, 40.0, 120.0)
        flat.release()
        val bytes = ByteArray(w * h)
        e.get(0, 0, bytes)
        e.release()
        val coverage = rowCoverage(bytes, w, h)
        val content = coverage.indices.filter { coverage[it] >= 0.25 }
        if (content.isEmpty()) {
            m.release()
            return q
        }
        val pad = (0.02 * h).toInt()
        val y0 = if (content.first() >= 0.08 * h) max(0, content.first() - pad) else 0
        val y1 = if (content.last() <= 0.92 * h) kotlin.math.min(h, content.last() + pad) else h
        if (y0 == 0 && y1 == h) {
            m.release()
            return q
        }
        val inv = m.inv()
        m.release()
        val flatCorners = MatOfPoint2f(
            Point(0.0, y0.toDouble()), Point(w.toDouble(), y0.toDouble()),
            Point(w.toDouble(), y1.toDouble()), Point(0.0, y1.toDouble()),
        )
        val back = MatOfPoint2f()
        org.opencv.core.Core.perspectiveTransform(flatCorners, back, inv)
        inv.release()
        val p = back.toArray()
        return doubleArrayOf(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y)
    }

    /**
     * For each row: share of 24 column bins that hold an edge pixel within
     * the 9-row band around it (pure, visible for tests). [edges] is a w x h
     * mask, non-zero = edge.
     */
    fun rowCoverage(edges: ByteArray, w: Int, h: Int, bins: Int = 24, band: Int = 9): DoubleArray {
        val rowBins = Array(h) { BooleanArray(bins) }
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (edges[y * w + x].toInt() != 0) rowBins[y][x * bins / w] = true
            }
        }
        val half = band / 2
        return DoubleArray(h) { y ->
            var hit = 0
            for (b in 0 until bins) {
                var any = false
                for (yy in max(0, y - half)..kotlin.math.min(h - 1, y + half)) {
                    if (rowBins[yy][b]) {
                        any = true
                        break
                    }
                }
                if (any) hit++
            }
            hit.toDouble() / bins
        }
    }

    /** Blob area over its quad's area. */
    private fun fillRatio(mask: Mat, q: DoubleArray): Double {
        val quadArea = abs(
            (0 until 4).sumOf { i ->
                val j = (i + 1) % 4
                q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1]
            } / 2.0,
        )
        if (quadArea <= 0) return 0.0
        val contours = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(mask.clone(), contours, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        hier.release()
        val biggest = contours.maxByOrNull { Imgproc.contourArea(it) } ?: return 0.0
        return Imgproc.contourArea(biggest) / quadArea
    }

    /** TL = min(x+y), TR = min(y−x), BR = max(x+y), BL = max(y−x). */
    private fun order(p: Array<Point>): DoubleArray {
        val tl = p.minBy { it.x + it.y }
        val br = p.maxBy { it.x + it.y }
        val tr = p.minBy { it.y - it.x }
        val bl = p.maxBy { it.y - it.x }
        return doubleArrayOf(tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y)
    }

    private fun percentile(gray: Mat, q: Double): Double {
        val bytes = ByteArray(gray.total().toInt())
        gray.get(0, 0, bytes)
        val hist = IntArray(256)
        for (b in bytes) hist[b.toInt() and 255]++
        val target = (bytes.size * q).toLong()
        var acc = 0L
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= target) return v.toDouble()
        }
        return 255.0
    }

    /** Otsu threshold of 0–255 values (pure, visible for tests). */
    fun otsu(values: List<Int>): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i].toDouble()
        var sumB = 0.0
        var wB = 0.0
        var best = 0.0
        var threshold = 0
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                threshold = t
            }
        }
        return threshold
    }
}
