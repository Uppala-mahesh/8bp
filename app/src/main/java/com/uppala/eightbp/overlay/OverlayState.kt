package com.uppala.eightbp.overlay

/** Shared, lock-free state between the capture thread and the overlay view. */
object OverlayState {
    @Volatile var frameCount: Long = 0L
}
