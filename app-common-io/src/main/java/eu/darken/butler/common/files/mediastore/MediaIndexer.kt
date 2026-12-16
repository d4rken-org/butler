package eu.darken.butler.common.files.mediastore

import dagger.Lazy
import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.APath
import eu.darken.butler.common.files.APathGateway
import eu.darken.butler.common.files.APathLookup
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.LookupOptions
import eu.darken.butler.common.files.local.LocalGateway
import eu.darken.butler.common.files.metadata.FileType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Hands files Butler wrote on shared or removable storage to the media scanner, so gallery and
 * media apps list them. Writers report through [notifyWritten], which never blocks and never
 * throws; the scan runs later on the app scope, in batches, and is best effort: paths still queued
 * when the process dies are not scanned.
 */
@Singleton
class MediaIndexer @Inject constructor(
    @AppScope private val appScope: CoroutineScope,
    private val dispatcherProvider: DispatcherProvider,
    private val settings: MediaIndexSettings,
    private val scanner: MediaScanner,
    private val pathFilter: MediaIndexPathFilter,
    private val localGateway: Lazy<LocalGateway>,
) {

    enum class WrittenAs {
        /** A regular file, e.g. a closed output stream: scanned without looking it up first. */
        FILE,

        /** Anything a move or rename produced: looked up first, a directory is scanned file by file. */
        FILE_OR_DIRECTORY,
    }

    private val lock = Any()
    private val pending = LinkedHashMap<String, WrittenAs>()
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)

    // Lazy, so a process that never writes (e.g. :isolated) never opens the settings store
    private val isEnabled: StateFlow<Boolean> by lazy {
        settings.isEnabled.flow
            .catch { log(TAG, WARN) { "Reading the setting failed: ${it.asLog()}" } }
            .stateIn(appScope, SharingStarted.Eagerly, true)
    }

    private val worker: Job by lazy { appScope.launch(dispatcherProvider.IO) { work() } }

    fun notifyWritten(path: APath<*>, writtenAs: WrittenAs) = enqueue(listOf(path to writtenAs))

    /**
     * Results of a finished operation. A directory is only expanded when none of the results lies
     * directly inside it: an operation that reports a directory together with its contents already
     * named every file, one that reports it alone moved it as a whole.
     */
    fun notifyWritten(results: Collection<APathLookup<*>>) {
        try {
            val parents = results.mapNotNullTo(HashSet()) { it.lookedUp.parent?.path }
            enqueue(
                results.mapNotNull { lookup ->
                    when (lookup.fileType) {
                        FileType.FILE -> lookup.lookedUp to WrittenAs.FILE
                        FileType.DIRECTORY -> lookup.lookedUp
                            .takeIf { it.path !in parents }
                            ?.let { it to WrittenAs.FILE_OR_DIRECTORY }
                        else -> null
                    }
                }
            )
        } catch (e: Exception) {
            log(TAG, WARN) { "notifyWritten(${results.size} results) failed: ${e.asLog()}" }
        }
    }

    private fun enqueue(entries: Collection<Pair<APath<*>, WrittenAs>>) {
        try {
            if (entries.isEmpty() || !isEnabled.value) return
            val accepted = entries.mapNotNull { (path, writtenAs) ->
                (path as? LocalPath)?.takeIf { pathFilter.isCandidate(it) }?.let { it.path to writtenAs }
            }
            if (accepted.isEmpty()) return
            synchronized(lock) {
                accepted.forEach { (path, writtenAs) ->
                    if (pending[path] != WrittenAs.FILE_OR_DIRECTORY) pending[path] = writtenAs
                }
            }
            worker.start()
            wakeUp.trySend(Unit)
        } catch (e: Exception) {
            log(TAG, WARN) { "notifyWritten(${entries.size} paths) failed: ${e.asLog()}" }
        }
    }

    private suspend fun work() {
        while (true) {
            wakeUp.receive()
            // Wait for the writes to settle, but never longer than MAX_WAIT after the first one
            withTimeoutOrNull(MAX_WAIT) {
                do {
                    val more = withTimeoutOrNull(DEBOUNCE) { wakeUp.receive() }
                } while (more != null)
            }
            try {
                drain()
            } catch (e: Exception) {
                rethrowIfWorkerCancelled()
                log(TAG, WARN) { "Media scan round failed: ${e.asLog()}" }
            }
        }
    }

    private suspend fun drain() {
        while (true) {
            val chunk = synchronized(lock) {
                val taken = pending.entries.take(BATCH_SIZE).map { it.key to it.value }
                taken.forEach { pending.remove(it.first) }
                taken
            }
            if (chunk.isEmpty()) return

            val paths = try {
                resolve(chunk)
            } catch (e: Exception) {
                rethrowIfWorkerCancelled()
                log(TAG, WARN) { "Resolving ${chunk.size} paths failed: ${e.asLog()}" }
                continue
            }

            paths.chunked(BATCH_SIZE).forEachIndexed { index, batch ->
                if (!settings.isEnabled.value()) {
                    val dropped = synchronized(lock) { pending.size.also { pending.clear() } }
                    log(TAG, INFO) { "Media scan turned off, dropping ${paths.size - index * BATCH_SIZE + dropped} paths" }
                    return
                }
                scan(batch)
            }
        }
    }

    private suspend fun resolve(chunk: List<Pair<String, WrittenAs>>): List<String> {
        val roots = pathFilter.currentRoots()
        val resolved = LinkedHashSet<String>()
        chunk.forEach { (raw, writtenAs) ->
            val path = LocalPath.build(raw)
            val scanPath = pathFilter.scanPathOrNull(path, roots) ?: return@forEach
            when (writtenAs) {
                WrittenAs.FILE -> resolved.add(scanPath.path)
                WrittenAs.FILE_OR_DIRECTORY -> resolved.addAll(resolveUnknown(path, scanPath, roots))
            }
        }
        return resolved.toList()
    }

    private suspend fun resolveUnknown(
        path: LocalPath,
        scanPath: LocalPath,
        roots: MediaIndexPathFilter.Roots,
    ): List<String> = try {
        val gateway = localGateway.get()
        when (gateway.lookup(path, LookupOptions(fallbackToUnknown = true)).fileType) {
            FileType.FILE -> listOf(scanPath.path)
            FileType.DIRECTORY -> gateway
                .walk(
                    path,
                    LookupOptions(),
                    APathGateway.WalkOptions(
                        onFilter = { pathFilter.scanPathOrNull(it.lookedUp, roots) != null },
                        onError = { lookup, e ->
                            log(TAG, WARN) { "Walking ${lookup.lookedUp} failed: ${e.asLog()}" }
                            true
                        },
                        followSymlinks = false,
                    ),
                )
                .filter { it.fileType == FileType.FILE }
                .map { pathFilter.scanPathOrNull(it.lookedUp, roots)?.path }
                .toList()
                .filterNotNull()
            else -> emptyList()
        }
    } catch (e: Exception) {
        rethrowIfWorkerCancelled()
        log(TAG, WARN) { "Looking up $path for the media scan failed: ${e.asLog()}" }
        emptyList()
    }

    private suspend fun scan(batch: List<String>) {
        log(TAG, INFO) { "Scanning ${batch.size} paths" }
        val result = try {
            scanner.scan(batch)
        } catch (e: Exception) {
            rethrowIfWorkerCancelled()
            MediaScanner.Result(requested = batch.size, completed = 0, indexed = 0, error = e)
        }
        when {
            result.error != null -> log(TAG, WARN) { "Media scan of ${batch.size} paths failed: ${result.error.asLog()}" }
            !result.isComplete -> log(TAG, WARN) {
                "Media scan timed out, ${result.completed} of ${result.requested} paths done"
            }
            else -> log(TAG, DEBUG) { "Media scan done, ${result.indexed} of ${result.requested} paths indexed" }
        }
    }

    /**
     * Ends the worker only for its own cancellation. A [CancellationException] from elsewhere, e.g. a
     * service lease cancelled inside the gateway, is a failed step: rethrowing it would end the only
     * worker for good, and nothing would be scanned until the process restarts.
     */
    private suspend fun rethrowIfWorkerCancelled() = currentCoroutineContext().ensureActive()

    companion object {
        internal const val BATCH_SIZE = 100
        internal val DEBOUNCE = 1.seconds
        internal val MAX_WAIT = 5.seconds
        private val TAG = logTag("IO", "MediaIndexer")
    }
}
