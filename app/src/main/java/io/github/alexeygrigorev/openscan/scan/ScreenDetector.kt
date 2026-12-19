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
import kotlin.math.max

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
        fine.release()
        Imgproc.GaussianBlur(gray, gray, Size(0.0, 0.0), 3.0)
        try {
            val hi = percentile(gray, 0.97)
            val m1 = Mat()
            Imgproc.threshold(gray, m1, hi * 0.62, 255.0, Imgproc.THRESH_BINARY)
            morph(m1, 25, 9)
            val first = quadOf(m1)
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
            return FloatArray(8) { (result[it] / scale).toFloat() }
        } finally {
            gray.release()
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
        // A lit slide has text and pictures (edges); a bright wall has almost none.
        return pool.maxByOrNull { c ->
            val area = Imgproc.contourArea(c)
            val m = Mat.zeros(e.size(), CvType.CV_8UC1)
            Imgproc.drawContours(m, listOf(c), 0, org.opencv.core.Scalar(255.0), -1)
            val inside = Mat()
            org.opencv.core.Core.bitwise_and(e, m, inside)
            val density = org.opencv.core.Core.countNonZero(inside) / area.coerceAtLeast(1.0)
            m.release()
            inside.release()
            kotlin.math.sqrt(area) * (density + 0.01)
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
