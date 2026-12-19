package io.github.alexeygrigorev.openscan

import io.github.alexeygrigorev.openscan.scan.ScreenDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTrimCoverageTest {

    @Test
    fun `text across the width covers every bin, a small figure only a few`() {
        val w = 240
        val h = 60
        val edges = ByteArray(w * h)
        // Row 10: edges every 5 px across the whole width (slide text).
        for (x in 0 until w step 5) edges[10 * w + x] = 1
        // Row 40: edges only in the first 20 px (a person at the side).
        for (x in 0 until 20 step 2) edges[40 * w + x] = 1
        val cov = ScreenDetector.rowCoverage(edges, w, h)
        assertEquals(1.0, cov[10], 1e-9)
        assertTrue("near text rows are covered too", cov[13] == 1.0)
        assertTrue("small figure stays under the 0.25 bar", cov[40] < 0.25)
        assertEquals(0.0, cov[25], 1e-9)
    }
}
