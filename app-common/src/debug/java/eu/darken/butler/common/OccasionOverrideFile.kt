package eu.darken.butler.common

import android.content.Context
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Debug builds only: `adb shell 'f=/sdcard/Android/data/<appId>/files/occasion-override; echo HALLOWEEN > $f && chmod 644 $f'`. */
internal object OccasionOverrideFile {
    private val TAG = logTag("Occasion", "Override")
    private const val FILENAME = "occasion-override"
    private const val MAX_CHARS = 64

    suspend fun read(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            val file = context.getExternalFilesDir(null)?.let { File(it, FILENAME) }
            if (file == null || !file.isFile) {
                null
            } else {
                file.bufferedReader().use { reader ->
                    val buffer = CharArray(MAX_CHARS)
                    val count = reader.read(buffer)
                    if (count > 0) String(buffer, 0, count) else ""
                }
            }
        } catch (e: IOException) {
            log(TAG, WARN) { "Can't read $FILENAME: ${e.asLog()}" }
            null
        } catch (e: SecurityException) {
            log(TAG, WARN) { "Can't read $FILENAME: ${e.asLog()}" }
            null
        }
    }
}
