package de.marcely.notifsyncer.overlay

import kotlin.math.roundToInt

/**
 * Where the floating bubble's window sits, in screen pixels from the top left. Shared by the overlay
 * service and the position setting, so both agree on what "at the edge" means.
 */
object BubblePosition {
    /** Stored value of a coordinate that was never chosen. */
    const val UNSET = -1

    /** The window around the bubble: the icon plus its 4 dp padding on each side. */
    fun windowSizePx(iconSizeDp: Int, density: Float): Int =
        ((iconSizeDp.coerceIn(36, 200) + 8) * density).toInt()

    /**
     * How far the window may stick out of the screen: its transparent padding, so the icon itself
     * can sit right at the edge but never leaves the screen.
     */
    fun overhangPx(density: Float): Int = (4 * density).toInt()

    /** The values one coordinate can take, from the left/top edge to the right/bottom edge. */
    data class Axis(val min: Int, val max: Int) {
        fun clamp(px: Int): Int = px.coerceIn(min, max)

        /** 0 at the left/top edge, 1 at the right/bottom edge. */
        fun fractionOf(px: Int): Float =
            if (max == min) 0f else (clamp(px) - min) / (max - min).toFloat()

        fun pxAt(fraction: Float): Int = min + (fraction.coerceIn(0f, 1f) * (max - min)).roundToInt()
    }

    fun axis(screenPx: Int, windowPx: Int, overhangPx: Int): Axis =
        Axis(-overhangPx, (screenPx - windowPx + overhangPx).coerceAtLeast(-overhangPx))

    /** Until a position is chosen, the bubble sits at the right edge. */
    fun defaultX(screenWidth: Int, windowPx: Int, overhangPx: Int): Int =
        axis(screenWidth, windowPx, overhangPx).max

    /** Until a position is chosen, the bubble is vertically centered. */
    fun defaultY(screenHeight: Int, windowPx: Int, overhangPx: Int): Int =
        axis(screenHeight, windowPx, overhangPx).clamp(screenHeight / 2 - windowPx / 2)
}
