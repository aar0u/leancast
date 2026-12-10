package io.leancast.domain.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Spec: receiver-app / media-playback — Surfacing the fullscreen player when a
 * cast starts or begins playing from the background service.
 */
class PlayerLaunchPolicyTest {
    @Test
    fun `natural end keeps the surface for next item but manual stop exits immediately`() {
        assertEquals(6000L, PlayerLaunchPolicy.finishDelayMs(TransportState.STOPPED, 500L))
        assertEquals(0L, PlayerLaunchPolicy.finishDelayMs(TransportState.STOPPED, 0L))
        assertEquals(1500L, PlayerLaunchPolicy.finishDelayMs(TransportState.NO_MEDIA_PRESENT))
        assertEquals(0L, PlayerLaunchPolicy.finishDelayMs(null))
        listOf(TransportState.TRANSITIONING, TransportState.PLAYING, TransportState.PAUSED_PLAYBACK).forEach {
            assertNull(PlayerLaunchPolicy.finishDelayMs(it, 500L))
        }
    }

    @Test
    fun `TRANSITIONING and PLAYING both surface the player activity`() {
        assertTrue(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.TRANSITIONING))
        assertTrue(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.PLAYING))
    }

    @Test
    fun `idle, paused, and stopped states do not surface the player activity`() {
        assertFalse(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.NO_MEDIA_PRESENT))
        assertFalse(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.PAUSED_PLAYBACK))
        assertFalse(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.STOPPED))
    }

    @Test
    fun `does not re-surface when player activity is already visible`() {
        assertFalse(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.TRANSITIONING, playerVisible = true))
        assertFalse(PlayerLaunchPolicy.shouldSurfacePlayer(TransportState.PLAYING, playerVisible = true))
    }
}
