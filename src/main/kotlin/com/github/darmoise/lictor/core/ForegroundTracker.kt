package com.github.darmoise.lictor.core

/**
 * Turns started/stopped signals of activities into foreground and background events. Going to the
 * background is debounced, so a configuration change (stop, then start) does not interrupt anything.
 */
internal class ForegroundTracker(
    private val scheduler: Scheduler,
    private val listener: Listener,
    private val debounceMillis: Long = LicensePolicy.BACKGROUND_DEBOUNCE_MS,
) {
    internal interface Listener {
        fun onForeground()
        fun onBackground()
    }

    private val lock = Any()
    private val started = HashSet<Int>()
    private var foreground = false
    private var pending: Cancellable? = null

    // The listener is called under the lock so that events keep their order; it only posts to the worker.

    /** [id] identifies the activity instance (for example its identity hash code). */
    fun activityStarted(id: Int) {
        synchronized(lock) {
            val wasEmpty = started.isEmpty()
            started.add(id)
            val hadPending = pending != null
            pending?.cancel()
            pending = null
            // A first start with no pending background event is a new foreground (also after checkNow()).
            if (!foreground || (wasEmpty && !hadPending)) {
                foreground = true
                listener.onForeground()
            }
        }
    }

    fun activityStopped(id: Int) {
        synchronized(lock) {
            // A stop of an activity that started before the library was created is ignored while another
            // activity is known to be visible.
            if (!started.remove(id) && started.isNotEmpty()) return
            if (started.isEmpty()) {
                pending?.cancel()
                pending = scheduler.schedule(debounceMillis) { fire() }
            }
        }
    }

    /** For a library created after the first activity started: marks the app as foreground and runs the checks. */
    fun checkNow() {
        synchronized(lock) {
            foreground = true
            listener.onForeground()
        }
    }

    private fun fire() {
        synchronized(lock) {
            pending = null
            if (started.isNotEmpty() || !foreground) return
            foreground = false
            listener.onBackground()
        }
    }
}
