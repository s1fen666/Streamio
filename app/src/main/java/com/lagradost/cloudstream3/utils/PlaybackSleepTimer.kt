package com.lagradost.cloudstream3.utils

import android.content.Context
import android.os.CountDownTimer
import java.util.Locale

/** Shared sleep timer with a persisted wall-clock deadline, so Activity recreation and process restart do not reset it. */
class PlaybackSleepTimer(
    context: Context,
    private val storageKey: String,
    private val onTimerTick: (String) -> Unit,
    private val onTimerFinished: () -> Unit
) {
    private val preferences = context.applicationContext.getSharedPreferences("streamio_sleep_timers", Context.MODE_PRIVATE)
    private var timer: CountDownTimer? = null

    fun start(minutes: Int) {
        require(minutes in 1..600) { "Sleep timer must be between 1 and 600 minutes" }
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        preferences.edit().putLong(storageKey, deadline).apply()
        startUntil(deadline)
    }

    /** Resume a saved timer after the player Activity/Fragment has been recreated or the app process restarted. */
    fun restore(): Boolean {
        val deadline = preferences.getLong(storageKey, 0L)
        if (deadline <= 0L) return false
        if (deadline <= System.currentTimeMillis()) {
            preferences.edit().remove(storageKey).apply()
            onTimerFinished()
            return true
        }
        startUntil(deadline)
        return true
    }

    private fun startUntil(deadline: Long) {
        timer?.cancel()
        val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
        timer = object : CountDownTimer(remaining, 1_000L) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = (millisUntilFinished / 1_000L).toInt()
                onTimerTick(String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60))
            }
            override fun onFinish() {
                timer = null
                preferences.edit().remove(storageKey).apply()
                onTimerFinished()
            }
        }.start()
    }

    /** Stop this instance's callback when its UI is destroyed, but retain the saved deadline. */
    fun pause() {
        timer?.cancel()
        timer = null
    }

    fun cancel() {
        pause()
        preferences.edit().remove(storageKey).apply()
    }
}
