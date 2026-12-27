package io.github.evilgenius79.spool

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Counts time spent with the app on screen and calls [onDue] once it reaches the chosen
 * number of minutes. Time away shorter than [FORGET_AFTER_MS] is not counted but does not
 * reset the count either; a longer absence starts a fresh session.
 */
class BreakTimer(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val onDue: (minutes: Int) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var minutes = 0
    private var watchedMs = 0L
    private var startedAt = 0L
    private var stoppedAt = 0L
    private var running = false

    private val fire = Runnable {
        val due = minutes
        watchedMs = 0
        startedAt = clock()
        schedule()
        onDue(due)
    }

    fun configure(minutes: Int) {
        this.minutes = minutes
        watchedMs = 0
        startedAt = clock()
        schedule()
    }

    fun start() {
        if (running) return
        running = true
        if (stoppedAt != 0L && clock() - stoppedAt > FORGET_AFTER_MS) watchedMs = 0
        startedAt = clock()
        schedule()
    }

    fun stop() {
        if (!running) return
        running = false
        watchedMs += clock() - startedAt
        stoppedAt = clock()
        handler.removeCallbacks(fire)
    }

    private fun schedule() {
        handler.removeCallbacks(fire)
        if (running && minutes > 0) {
            handler.postDelayed(fire, (minutes * 60_000L - watchedMs).coerceAtLeast(0))
        }
    }

    companion object {
        const val FORGET_AFTER_MS = 5 * 60_000L
    }
}
