package io.leancast.domain.cast

/**
 * Decides when the background receiver service should surface the fullscreen
 * player activity in response to transport state transitions.
 */
object PlayerLaunchPolicy {
    fun finishDelayMs(state: TransportState?, completedDurationMs: Long = 0L): Long? = when (state) {
        null -> 0L
        TransportState.NO_MEDIA_PRESENT -> 1500L
        // Senders polling every three seconds need time to load the next item without losing the surface.
        TransportState.STOPPED -> if (completedDurationMs > 0L) 6000L else 0L
        else -> null
    }

    /**
     * Returns true when transitioning to [state] should bring the player
     * activity to the foreground.
     *
     * Covering both [TransportState.TRANSITIONING] and [TransportState.PLAYING]
     * ensures that if the initial `TRANSITIONING` launch occurs while the screen
     * or launcher is still settling, or when playback resumes from pause/prepare,
     * the player is surfaced reliably.
     */
    @JvmOverloads
    fun shouldSurfacePlayer(state: TransportState, playerVisible: Boolean = false): Boolean {
        if (playerVisible) return false
        return when (state) {
            TransportState.TRANSITIONING, TransportState.PLAYING -> true
            TransportState.NO_MEDIA_PRESENT, TransportState.PAUSED_PLAYBACK, TransportState.STOPPED -> false
        }
    }
}
