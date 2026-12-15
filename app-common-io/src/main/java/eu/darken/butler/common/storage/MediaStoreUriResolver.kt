package eu.darken.butler.common.storage

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.LocalPath
import java.io.File
import javax.inject.Inject

/**
 * Resolves a MediaStore item URI to the file it indexes, via the row's DATA column.
 *
 * Handles URIs like:
 * - content://media/external/downloads/16 (what Chrome hands out when opening a download)
 * - content://media/external_primary/images/media/42
 */
@Reusable
class MediaStoreUriResolver @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun resolve(uri: Uri): LocalPath? {
        if (uri.authority != MediaStore.AUTHORITY) return null

        val data = try {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (!c.moveToFirst() || c.isNull(0)) null else c.getString(0)
            }
        } catch (e: Exception) {
            log(TAG, WARN) { "Failed to query $uri: ${e.asLog()}" }
            return null
        }

        val file = data?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (file == null || !file.isAbsolute) {
            log(TAG, WARN) { "No usable path for $uri: $data" }
            return null
        }
        return LocalPath.build(file)
    }

    companion object {
        private val TAG = logTag("Storage", "MediaStoreUriResolver")
    }
}
