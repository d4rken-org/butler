package eu.darken.butler.explorer.core

import android.os.SystemClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Whether a tab was off screen long enough that its listing may be stale.
 *
 * Measured on elapsed realtime: it keeps counting through deep sleep, where a monotonic clock
 * stops, and it does not jump with wall-clock changes.
 */
class ExplorerAwayTracker(
    private val elapsedRealtime: () -> Duration = { SystemClock.elapsedRealtime().milliseconds },
) {

    private val lock = Any()
    private var hiddenAt: Duration? = null

    fun onHidden() = synchronized(lock) {
        hiddenAt = elapsedRealtime()
    }

    /** True when the preceding [onHidden] is at least [AWAY_THRESHOLD] ago; consumes it either way. */
    fun onShown(): Boolean = synchronized(lock) {
        val since = hiddenAt ?: return false
        hiddenAt = null
        elapsedRealtime() - since >= AWAY_THRESHOLD
    }

    companion object {
        val AWAY_THRESHOLD = 1.minutes
    }
}
