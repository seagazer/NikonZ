package com.seagazer.nikz.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerInfoPanelMotionTest {
    @Test
    fun dragUpRevealsDetailsProportionally() {
        assertEquals(0.5f, ViewerInfoPanelMotion.progressAfterDrag(0f, -300f, 600f), 0.0001f)
        assertEquals(0.75f, ViewerInfoPanelMotion.progressAfterDrag(0.25f, -300f, 600f), 0.0001f)
    }

    @Test
    fun dragDownHidesDetailsProportionally() {
        assertEquals(0.5f, ViewerInfoPanelMotion.progressAfterDrag(1f, 300f, 600f), 0.0001f)
        assertEquals(0.1f, ViewerInfoPanelMotion.progressAfterDrag(0.4f, 180f, 600f), 0.0001f)
    }

    @Test
    fun dragIsClampedToCollapsedAndExpanded() {
        assertEquals(1f, ViewerInfoPanelMotion.progressAfterDrag(0.9f, -600f, 600f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.progressAfterDrag(0.1f, 600f, 600f), 0.0001f)
    }

    @Test
    fun zeroRangeKeepsCurrentProgressClamped() {
        assertEquals(0.3f, ViewerInfoPanelMotion.progressAfterDrag(0.3f, -100f, 0f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.progressAfterDrag(-1f, -100f, 0f), 0.0001f)
        assertEquals(1f, ViewerInfoPanelMotion.progressAfterDrag(2f, -100f, 0f), 0.0001f)
    }

    @Test
    fun slowReleaseSnapsByHalfwayThreshold() {
        assertEquals(0f, ViewerInfoPanelMotion.settleTarget(0.49f, 0f, 300f), 0.0001f)
        assertEquals(1f, ViewerInfoPanelMotion.settleTarget(0.5f, 0f, 300f), 0.0001f)
        assertEquals(1f, ViewerInfoPanelMotion.settleTarget(0.9f, 100f, 300f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.settleTarget(0.1f, -100f, 300f), 0.0001f)
    }

    @Test
    fun fastUpwardFlingExpandsFromSmallProgress() {
        assertEquals(1f, ViewerInfoPanelMotion.settleTarget(0.05f, -301f, 300f), 0.0001f)
    }

    @Test
    fun fastDownwardFlingCollapsesFromLargeProgress() {
        assertEquals(0f, ViewerInfoPanelMotion.settleTarget(0.95f, 301f, 300f), 0.0001f)
    }

    @Test
    fun dragConsumptionIsClampedToRemainingTravel() {
        assertEquals(-300f, ViewerInfoPanelMotion.consumeDragDelta(-300f, 0f, 600f), 0.0001f)
        assertEquals(-200f, ViewerInfoPanelMotion.consumeDragDelta(-300f, 2f / 3f, 600f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.consumeDragDelta(-300f, 1f, 600f), 0.0001f)
        assertEquals(150f, ViewerInfoPanelMotion.consumeDragDelta(200f, 0.25f, 600f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.consumeDragDelta(200f, 0f, 600f), 0.0001f)
    }

    @Test
    fun dragConsumptionIsEmptyWithoutTravel() {
        assertEquals(0f, ViewerInfoPanelMotion.consumeDragDelta(-200f, 0.4f, 0f), 0.0001f)
        assertEquals(0f, ViewerInfoPanelMotion.consumeDragDelta(0f, 0.4f, 600f), 0.0001f)
    }
}
