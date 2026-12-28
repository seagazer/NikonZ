package com.seagazer.nikz.ui

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalGalleryScrollTest {
    private val cell = 300
    private val header = 100
    private val gap = 20

    @Test
    fun continuousGridCountsWholeRowsBeforeFirstVisibleItem() {
        val flags = List(7) { false }
        // Index 3 starts row 2; index 6 starts row 3.
        assertEquals(cell + gap, LocalGalleryScroll.distanceToTopPx(flags, 3, 0, cell, header, gap))
        assertEquals(2 * (cell + gap), LocalGalleryScroll.distanceToTopPx(flags, 6, 0, cell, header, gap))
        assertEquals(2 * (cell + gap) + 42, LocalGalleryScroll.distanceToTopPx(flags, 6, 42, cell, header, gap))
    }

    @Test
    fun timelineHeadersCountAsFullRows() {
        // [H, C, C, C, C, H, C] -> lines: H0 | C1,C2,C3 | C4 | H5 | C6
        val flags = listOf(true, false, false, false, false, true, false)
        val heading = header + gap
        val row = cell + gap
        assertEquals(heading, LocalGalleryScroll.distanceToTopPx(flags, 1, 0, cell, header, gap))
        assertEquals(heading + row, LocalGalleryScroll.distanceToTopPx(flags, 4, 0, cell, header, gap))
        assertEquals(heading + 2 * row, LocalGalleryScroll.distanceToTopPx(flags, 5, 0, cell, header, gap))
        assertEquals(2 * heading + 2 * row, LocalGalleryScroll.distanceToTopPx(flags, 6, 0, cell, header, gap))
    }

    @Test
    fun timelineOffFollowsSameCellPackingWithoutHeaders() {
        val flags = List(10) { false }
        assertEquals(3 * (cell + gap) + 13, LocalGalleryScroll.distanceToTopPx(flags, 9, 13, cell, header, gap))
    }

    @Test
    fun topEdgeReturnsOffsetOnly() {
        val flags = listOf(true, false, false)
        assertEquals(0, LocalGalleryScroll.distanceToTopPx(flags, 0, 0, cell, header, gap))
        assertEquals(37, LocalGalleryScroll.distanceToTopPx(flags, 0, 37, cell, header, gap))
    }

    @Test
    fun durationGrowsWithDistanceAndClamps() {
        val density = Density(2f)
        val near = LocalGalleryScroll.durationMs(100 * 2, density)
        val mid = LocalGalleryScroll.durationMs(4_000 * 2, density)
        val far = LocalGalleryScroll.durationMs(30_000 * 2, density)
        assertEquals(260, near)
        assertTrue(mid in 261..699)
        assertEquals(700, far)
        assertTrue(near <= mid && mid <= far)
    }
}
