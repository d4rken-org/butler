package eu.darken.butler.common

import android.content.Context

/** The occasion override is a debug-build feature; this build type has no reader. */
internal object OccasionOverrideFile {
    // Returns without suspending, so a resume refreshes the calendar occasion before the next frame
    @Suppress("RedundantSuspendModifier", "UNUSED_PARAMETER")
    suspend fun read(context: Context): String? = null
}
