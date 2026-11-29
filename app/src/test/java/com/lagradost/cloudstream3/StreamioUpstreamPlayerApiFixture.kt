package com.lagradost.cloudstream3

/**
 * Isolated test fixture. Simulated upstream contract v1.
 * Copilot must adapt this fixture to the v2 contract described by the test.
 * This file is test-only and must never be merged into the production branch.
 */
interface LegacyPlayerCallbacks {
    fun controlsReady()
    fun rotationChanged(locked: Boolean)
}

class StreamioPlayerIntegration : LegacyPlayerCallbacks {
    var controlsInitialized: Boolean = false
        private set
    var rotationLocked: Boolean = false
        private set

    override fun controlsReady() {
        controlsInitialized = true
    }

    override fun rotationChanged(locked: Boolean) {
        rotationLocked = locked
    }
}
