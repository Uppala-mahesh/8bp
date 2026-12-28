package com.uppala.eightbp.overlay

import com.uppala.eightbp.prediction.Prediction

/** Ball position in table space with its detected identity label. */
data class OverlayBall(val x: Double, val y: Double, val cue: Boolean, val label: String)

/**
 * Immutable snapshot handed from the capture thread to the overlay view.
 * [corners] holds TL,TR,BR,BL as fractions of frame width/height (empty = no table yet).
 * [scene] optionally carries a synthetic ARGB frame for the Demo-table fallback.
 */
data class OverlaySnapshot(
    val frameWidth: Int,
    val frameHeight: Int,
    val corners: DoubleArray,
    val balls: List<OverlayBall>,
    val cue: OverlayBall?,
    val detectionTimestampMs: Long,
    val prediction: Prediction?,
    val aimAngleDeg: Double,
    val timestampMs: Long,
    val scene: IntArray? = null
)

/** Shared, lock-free state between the capture thread and the overlay view. */
object OverlayState {
    @Volatile var frameCount: Long = 0L
    @Volatile var serviceRunning: Boolean = false
    @Volatile var snapshot: OverlaySnapshot? = null
}