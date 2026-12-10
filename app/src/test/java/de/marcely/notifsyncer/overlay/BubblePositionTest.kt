package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class BubblePositionTest {
    private val axis = BubblePosition.axis(screenPx = 1080, windowPx = 168, overhangPx = 10)

    @Test
    fun edgesLeaveOnlyThePaddingOutsideTheScreen() {
        assertEquals(-10, axis.pxAt(0f))
        assertEquals(922, axis.pxAt(1f))
    }

    @Test
    fun fractionRoundTrips() {
        for (percent in 0..100) {
            val fraction = percent / 100f
            assertEquals(fraction, axis.fractionOf(axis.pxAt(fraction)), 0.001f)
        }
    }

    @Test
    fun positionsOffScreenAreClamped() {
        assertEquals(0f, axis.fractionOf(-500), 0f)
        assertEquals(1f, axis.fractionOf(5000), 0f)
        assertEquals(922, axis.pxAt(2f))
    }

    @Test
    fun screenSmallerThanTheBubbleHasASinglePosition() {
        val tiny = BubblePosition.axis(screenPx = 100, windowPx = 168, overhangPx = 10)
        assertEquals(-10, tiny.pxAt(1f))
        assertEquals(0f, tiny.fractionOf(-10), 0f)
    }

    @Test
    fun defaultIsRightEdgeAndVerticallyCentered() {
        assertEquals(922, BubblePosition.defaultX(1080, 168, 10))
        assertEquals(1116, BubblePosition.defaultY(2400, 168, 10))
    }
}
