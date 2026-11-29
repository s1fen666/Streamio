package com.lagradost.cloudstream3.utils

import android.os.CountDownTimer
import java.util.Locale

/** Shared sleep-timer countdown used by both CloudStream and Telegram playback. */
class PlaybackSleepTimer(
    private val onTimerTick: (String) -> Unit,
    private val onTimerFinished: () -> Unit
) {
    private var timer: CountDownTimer? = null

    fun start(minutes: Int) {
        require(minutes in 1..600) { "Sleep timer must be between 1 and 600 minutes" }
        cancel()
        timer = object : CountDownTimer(minutes * 60_000L, 1_000L) {
            override fun onTick(millisUntilFinished: Long) {
                val seconds = (millisUntilFinished / 1_000L).toInt()
                onTimerTick(String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60))
            }
            override fun onFinish() {
                timer = null
                onTimerFinished()
            }
        }.start()
    }
    fun cancel() {
        timer?.cancel()
        timer = null
    }
}
