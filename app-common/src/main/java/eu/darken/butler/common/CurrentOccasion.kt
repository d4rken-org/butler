package eu.darken.butler.common

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.repeatOnLifecycle
import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import kotlinx.coroutines.launch

/**
 * The occasion the app dresses up for: a debug build's `occasion-override` file, else the calendar.
 * Snapshot state, so composables that read [value] follow a refresh.
 */
object CurrentOccasion {
    private val TAG = logTag("Occasion")

    var value: Period by mutableStateOf(Occasions.current())
        private set

    /** Re-reads the occasion on every resume of [lifecycle], the first one included. */
    fun bindTo(lifecycle: Lifecycle, context: Context) {
        lifecycle.coroutineScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh(context) }
        }
    }

    suspend fun refresh(context: Context) {
        val raw = OccasionOverrideFile.read(context)
        val forced = parseOccasionOverride(raw)
        if (forced != null) log(TAG) { "Occasion forced to $forced" }
        value = forced ?: Occasions.current()
    }

    @VisibleForTesting
    internal fun set(period: Period) {
        value = period
    }
}

/** `" halloween\n"` -> [Period.HALLOWEEN], `"none"` -> [Period.NONE], `""` or `"easter"` -> null. */
internal fun parseOccasionOverride(raw: String?): Period? {
    val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return Period.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
}
