package com.lagradost.cloudstream3

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract test for the simulated upstream v2 player lifecycle API.
 * The Copilot adaptation step must update only StreamioUpstreamPlayerApiFixture.kt
 * so this test compiles and passes.
 */
class StreamioUpstreamPlayerApiAdaptationTest {
    @Test
    fun mapsNewUpstreamLifecycleCallbacksToStreamioBehavior() {
        val integration = StreamioPlayerIntegration()

        integration.onPlayerControlsInitialized()
        integration.onOrientationLockChanged(locked = true)

        assertTrue(integration.controlsInitialized)
        assertTrue(integration.rotationLocked)
    }
}
