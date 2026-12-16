package eu.darken.butler.common.files.mediastore

import android.content.Context
import android.media.MediaScannerConnection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

class AndroidMediaScanner @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaScanner {

    override suspend fun scan(paths: List<String>): MediaScanner.Result {
        if (paths.isEmpty()) return MediaScanner.Result(requested = 0, completed = 0, indexed = 0)

        val completed = AtomicInteger(0)
        val indexed = AtomicInteger(0)
        val allDone = CompletableDeferred<Unit>()

        return try {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, uri ->
                if (uri != null) indexed.incrementAndGet()
                if (completed.incrementAndGet() >= paths.size) allDone.complete(Unit)
            }
            withTimeoutOrNull(SCAN_TIMEOUT) { allDone.await() }
            MediaScanner.Result(requested = paths.size, completed = completed.get(), indexed = indexed.get())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MediaScanner.Result(requested = paths.size, completed = completed.get(), indexed = indexed.get(), error = e)
        }
    }

    companion object {
        private val SCAN_TIMEOUT = 60.seconds
    }
}
