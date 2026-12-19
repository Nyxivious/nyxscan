package io.github.alexeygrigorev.openscan.scan

import android.graphics.Bitmap

/**
 * Android seam for the enhancement filters (item 6): moves pixels between
 * [Bitmap] and the pure [FilterPixels] kernels. Bitmap allocation failures
 * (OOM on huge pages) surface as null so export can fall back to the
 * original instead of crashing.
 */
object ScanFilters {

    /** Applies [filter] to [source], returning a new bitmap (never mutates). */
    fun apply(source: Bitmap, filter: ScanFilter): Bitmap? = apply(source, ScanEnhancement(filter))

    fun apply(source: Bitmap, enhancement: ScanEnhancement): Bitmap? {
        val filter = enhancement.filter
        if (filter == ScanFilter.ORIGINAL) return source
        return try {
            val screenLike = filter == ScanFilter.SCREEN ||
                (filter == ScanFilter.SMART && SmartPixels.looksLikeScreen(source.width, source.height))
            val input = if (screenLike) capForScreen(source) else source
            val w = input.width
            val h = input.height
            val pixels = IntArray(w * h)
            input.getPixels(pixels, 0, w, 0, 0, w, h)
            if (input !== source) input.recycle()
            val out = when (filter) {
                ScanFilter.SMART -> SmartPixels.apply(pixels, w, h)
                ScanFilter.SCREEN -> ScreenPixels.apply(pixels, w, h)
                ScanFilter.DOCUMENT -> FilterPixels.applyDocument(pixels, w, h)
                ScanFilter.BLACK_WHITE -> FilterPixels.applyBlackWhite(pixels, w, h, enhancement.intensity)
                ScanFilter.GRAYSCALE -> FilterPixels.applyGrayscale(pixels)
                ScanFilter.ORIGINAL -> pixels
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                it.setPixels(out, 0, w, 0, 0, w, h)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /** Slides need no more than [SCREEN_MAX_EDGE] px; the float passes are memory-hungry. */
    private const val SCREEN_MAX_EDGE = 2600

    private fun capForScreen(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= SCREEN_MAX_EDGE) return source
        val s = SCREEN_MAX_EDGE.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * s).toInt().coerceAtLeast(1),
            (source.height * s).toInt().coerceAtLeast(1),
            true,
        )
    }
}
