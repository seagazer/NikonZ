package com.seagazer.nikz.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HistogramTest {
    private val centerBin = 128 * HistogramData.BINS / 256

    @Test
    fun emptyOrTransparentPixels_returnNull() {
        assertNull(computeHistogram(IntArray(0)))
        assertNull(computeHistogram(IntArray(16) { 0x00FF8040 }))
    }

    @Test
    fun midGray_landsInCenterBinOfEveryChannel() {
        val pixels = IntArray(10) { 0xFF808080.toInt() }
        val histogram = computeHistogram(pixels)
        assertNotNull(histogram)
        histogram!!
        assertEquals(1f, histogram.red[centerBin], 0.0001f)
        assertEquals(1f, histogram.green[centerBin], 0.0001f)
        assertEquals(1f, histogram.blue[centerBin], 0.0001f)
        var nonZero = 0
        for (i in 0 until HistogramData.BINS) {
            if (histogram.red[i] > 0f) nonZero++
        }
        assertEquals(1, nonZero)
    }

    @Test
    fun channelsAreSeparatedPerColor() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val histogram = computeHistogram(intArrayOf(red, green, blue))
        assertNotNull(histogram)
        histogram!!
        val last = HistogramData.BINS - 1
        // No interior bins exist, so extremes normalize against the global peak (2 pixels per bin).
        assertEquals(0.5f, histogram.red[last], 0.0001f)
        assertEquals(1f, histogram.red[0], 0.0001f)
        assertEquals(0.5f, histogram.green[last], 0.0001f)
        assertEquals(1f, histogram.green[0], 0.0001f)
        assertEquals(0.5f, histogram.blue[last], 0.0001f)
        assertEquals(1f, histogram.blue[0], 0.0001f)
    }

    @Test
    fun clippedExtremeBinsDoNotFlattenInteriorNormalization() {
        val white = 0xFFFFFFFF.toInt()
        val midGray = 0xFF808080.toInt()
        val pixels = IntArray(101) { if (it == 0) midGray else white }
        val histogram = computeHistogram(pixels)
        assertNotNull(histogram)
        histogram!!
        // Interior bins normalize against the interior peak, not the clipped white spike.
        assertEquals(1f, histogram.red[centerBin], 0.0001f)
        assertEquals(100f, histogram.red[HistogramData.BINS - 1], 0.001f)
    }

    @Test
    fun allClippedWhite_stillNormalizesByExtremeBins() {
        val white = 0xFFFFFFFF.toInt()
        val histogram = computeHistogram(IntArray(4) { white })
        assertNotNull(histogram)
        histogram!!
        assertEquals(1f, histogram.red[HistogramData.BINS - 1], 0.0001f)
        assertEquals(1f, histogram.green[HistogramData.BINS - 1], 0.0001f)
        assertEquals(1f, histogram.blue[HistogramData.BINS - 1], 0.0001f)
    }

    @Test
    fun transparentPixelsAreExcludedFromCounts() {
        val transparentWhite = 0x00FFFFFF
        val midGray = 0xFF808080.toInt()
        val histogram = computeHistogram(intArrayOf(transparentWhite, midGray))
        assertNotNull(histogram)
        histogram!!
        assertEquals(1f, histogram.red[centerBin], 0.0001f)
        // The transparent white pixel must not raise the clipped bin.
        assertEquals(0f, histogram.red[HistogramData.BINS - 1], 0.0001f)
    }
}
