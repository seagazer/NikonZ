package com.seagazer.nikz.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GridScrollbarGeometryTest {
    @Test
    fun shortContentHasNoThumb() {
        assertNull(GridScrollbarGeometry.thumb(6, 6, 0, 0, 500))
        assertNull(GridScrollbarGeometry.thumb(0, 0, 0, 0, 0))
        assertNull(GridScrollbarGeometry.thumb(4, 6, 0, 0, 500))
        assertNull(GridScrollbarGeometry.thumb(10, 0, 0, 0, 500))
    }

    @Test
    fun thumbHeightIsVisibleShareWithMinimum() {
        val thumb = GridScrollbarGeometry.thumb(100, 20, 0, 0, 500)!!
        assertEquals(0.2f, thumb.heightFraction, 0.0001f)
        val tiny = GridScrollbarGeometry.thumb(1000, 10, 0, 0, 500)!!
        assertEquals(GridScrollbarGeometry.MIN_THUMB_FRACTION, tiny.heightFraction, 0.0001f)
    }

    @Test
    fun scrollFractionTracksTopMiddleBottom() {
        assertEquals(0f, GridScrollbarGeometry.thumb(100, 20, 0, 0, 500)!!.scrollFraction, 0.0001f)
        assertEquals(0.5f, GridScrollbarGeometry.thumb(100, 20, 40, 0, 500)!!.scrollFraction, 0.0001f)
        assertEquals(1f, GridScrollbarGeometry.thumb(100, 20, 80, 0, 500)!!.scrollFraction, 0.0001f)
    }

    @Test
    fun partialFirstItemOffsetAdvancesThumbAndClamps() {
        val half = GridScrollbarGeometry.thumb(100, 20, 40, 250, 500)!!
        assertEquals(0.50625f, half.scrollFraction, 0.0001f)
        val over = GridScrollbarGeometry.thumb(100, 20, 90, 500, 500)!!
        assertEquals(1f, over.scrollFraction, 0.0001f)
        val noSize = GridScrollbarGeometry.thumb(100, 20, 40, 250, 0)!!
        assertEquals(0.5f, noSize.scrollFraction, 0.0001f)
    }
}
