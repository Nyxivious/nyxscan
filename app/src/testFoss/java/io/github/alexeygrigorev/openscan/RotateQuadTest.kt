package io.github.alexeygrigorev.openscan

import io.github.alexeygrigorev.openscan.ui.BatchScanViewModel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RotateQuadTest {

    // 100 x 50 image, box from (10,5) to (40,20): TL, TR, BR, BL.
    private val quad = floatArrayOf(10f, 5f, 40f, 5f, 40f, 20f, 10f, 20f)

    @Test
    fun `no turn keeps the quad`() {
        assertArrayEquals(quad, BatchScanViewModel.rotateQuadClockwise(quad, 100, 50, 0), 0.001f)
    }

    @Test
    fun `quarter turn clockwise moves the box and keeps corner order`() {
        // (x, y) -> (h - y, x) on a 50 x 100 result.
        val out = BatchScanViewModel.rotateQuadClockwise(quad, 100, 50, 90)!!
        assertArrayEquals(floatArrayOf(30f, 10f, 45f, 10f, 45f, 40f, 30f, 40f), out, 0.001f)
    }

    @Test
    fun `half turn flips both axes`() {
        val out = BatchScanViewModel.rotateQuadClockwise(quad, 100, 50, 180)!!
        assertArrayEquals(floatArrayOf(60f, 30f, 90f, 30f, 90f, 45f, 60f, 45f), out, 0.001f)
    }

    @Test
    fun `three quarter turn`() {
        // (x, y) -> (y, w - x)
        val out = BatchScanViewModel.rotateQuadClockwise(quad, 100, 50, 270)!!
        assertArrayEquals(floatArrayOf(5f, 60f, 20f, 60f, 20f, 90f, 5f, 90f), out, 0.001f)
    }

    @Test
    fun `null stays null`() {
        assertNull(BatchScanViewModel.rotateQuadClockwise(null, 10, 10, 90))
    }
}
