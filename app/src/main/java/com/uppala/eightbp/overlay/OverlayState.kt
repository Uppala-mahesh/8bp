package com.uppala.eightbp.overlay

/** Ball position in table space, with a flag for the cue ball. */
data class OverlayBall(val x: Double, val y: Double, val cue: Boolean)

/** Immutable snapshot handed from the capture thread to the overlay view. */
data class OverlayDetection(
    val frameWidth: Int,
    val frameHeight: Int,
    val corners: DoubleArray,
    val balls: List<OverlayBall>,
    val cue: OverlayBall?,
    val timestampMs: Long
)

/** Shared, lock-free state between the capture thread and the overlay view. */
object OverlayState {
    @Volatile var frameCount: Long = 0L
    @Volatile var serviceRunning: Boolean = false
    @Volatile var detection: OverlayDetection? = null
}
