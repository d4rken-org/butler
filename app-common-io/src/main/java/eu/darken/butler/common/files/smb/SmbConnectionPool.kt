package eu.darken.butler.common.files.smb

import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.debug.logging.Logging.Priority.INFO
import eu.darken.butler.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.SmbPath
import eu.darken.butler.common.files.smb.credentials.SmbCredentialStore
import eu.darken.butler.common.files.smb.location.SmbLocation
import eu.darken.butler.common.files.smb.location.SmbLocationManager
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import eu.darken.smb.SmbCredentials
import eu.darken.smb.SmbEndpoint
import eu.darken.smb.SmbServer
import eu.darken.smb.SmbShare
import eu.darken.smb.SmbShareInfo
import eu.darken.smb.SmbPath as LibraryPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * Keeps one SMB session per (location, share, credential generation) alive across operations. A share
 * location has one share, a server entry one per share that was opened below its root.
 *
 * Every operation and every stream or file handle handed out holds a lease on the generation it
 * came from. Retiring a generation waits for its last lease before disconnecting it. An already
 * disconnected share is replaced on acquisition; active leases then observe its transport failure.
 */
@Singleton
class SmbConnectionPool @Inject constructor(
    @AppScope private val appScope: CoroutineScope,
    private val locationManager: SmbLocationManager,
    private val credentialStore: SmbCredentialStore,
    private val clientFactory: SmbClientFactory,
    private val upgradeRepo: UpgradeRepo,
) {

    /**
     * Network shares are a Pro feature. Every entry point below goes through here, so this covers every
     * SMB byte - including the primitives [SmbGateway] inherits from [SmbFileSystemOps] rather than
     * overriding, and the streams and file handles a lease outlives.
     */
    internal suspend fun requirePro() {
        if (!upgradeRepo.hasProAccess()) throw SmbProRequiredException()
    }

    /** A live share plus the lease keeping it alive. Closing it twice is a no-op. */
    class Lease(
        val location: SmbLocation,
        val share: SmbShare,
        private val onRelease: () -> Unit,
    ) : AutoCloseable {
        private var released = false

        /** [path] as the server addresses it on [share]. */
        fun relativePath(path: SmbPath): LibraryPath = LibraryPath(location.segmentsInShare(path))

        @Synchronized
        override fun close() {
            if (released) return
            released = true
            onRelease()
        }
    }

    private data class Key(val locationId: Uuid, val share: String, val credentialVersion: Int)

    private class Generation(
        val key: Key,
        val location: SmbLocation,
        val share: SmbShare,
    ) {
        var leases: Int = 0
        var stale: Boolean = false
        var idleSince: Long = Clock.System.now().toEpochMilliseconds()
    }

    private val lock = Mutex()
    private val generations = mutableMapOf<Key, Generation>()

    /**
     * Bumped by [evict] and [close], both under [lock]. A connect that started under an older value
     * was overtaken by them, so its session is never published.
     */
    private val evictionEpochs = mutableMapOf<Uuid, Long>()
    private var closeEpoch = 0L

    init {
        credentialStore.evictions
            .onEach { evict(it) }
            .launchIn(appScope)

        appScope.launch {
            while (isActive) {
                delay(IDLE_CHECK_INTERVAL)
                trimIdle()
            }
        }
    }

    /**
     * Runs [block] against the live share [path] is on.
     *
     * @param retryOnTransportLoss only for operations that are safe to repeat. A create, delete,
     * rename or write may have reached the server before the transport died, replaying it could
     * destroy the wrong thing or duplicate work, so those pass false and surface the failure.
     */
    suspend fun <R> use(
        path: SmbPath,
        retryOnTransportLoss: Boolean,
        block: suspend (Lease) -> R,
    ): R {
        requirePro()
        try {
            return acquire(path).use { block(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!retryOnTransportLoss || !SmbStatusMapper.isTransportLost(e)) throw e
            log(TAG, WARN) { "Transport lost, reconnecting once: ${e.asLog()}" }
        }

        evict(path.locationId)
        return acquire(path).use { block(it) }
    }

    /**
     * Leases the share [path] is on, for callers that keep it open (streams, file handles). The caller
     * MUST close the returned lease, even when its own close throws.
     *
     * @throws IllegalArgumentException for a server entry's root, which is on no share
     */
    suspend fun acquire(path: SmbPath): Lease {
        requirePro()
        val location = locationManager.get(path.locationId)
            ?: throw SmbUnreachableException(path.locationId.toString())
        val share = requireNotNull(location.shareOf(path)) { "The root of server entry ${location.id} has no share" }

        val key = Key(location.id, share, location.credentialVersion)

        repeat(CONNECT_ATTEMPTS) {
            var displaced: Generation? = null
            val reused = lock.withLock {
                val cached = generations[key]?.takeIf {
                    !it.stale && it.share.connected
                }
                when {
                    cached == null -> null
                    // The key only covers the share and the credential generation, so an edited host,
                    // port, base path or domain would otherwise keep being served from the old endpoint.
                    !cached.location.hasSameEndpoint(location) -> {
                        displaced = generations.remove(key)
                        null
                    }

                    else -> cached.takeIf { lease(it) }
                }
            }
            displaced?.let { markStale(it) }

            val generation = reused ?: connect(location, key)

            if (generation != null) {
                return Lease(generation.location, generation.share) { release(generation) }
            }
        }

        throw SmbUnreachableException(location.endpointLabel)
    }

    /**
     * Takes the first lease on a generation. Only ever called while [lock] is held, because
     * [trimIdle] collects on that same lock: checking and leasing in one go is what stops the idle
     * sweep from closing a session between it being picked and it reaching the caller.
     *
     * @return false if the generation went stale first, the caller then connects a fresh one.
     */
    private fun lease(generation: Generation): Boolean = synchronized(generation) {
        if (generation.stale) {
            false
        } else {
            generation.leases++
            true
        }
    }

    /**
     * @return the leased generation, or null if it went stale before it could be leased or the
     * location was evicted while connecting. The caller then connects anew.
     */
    private suspend fun connect(location: SmbLocation, key: Key): Generation? {
        val shareName = key.share
        val endpoint = location.endpointLabel
        val epoch = lock.withLock { epochOf(location.id) }

        val fresh = withCredentials(location) { credentials ->
            try {
                val share = clientFactory.create().connect(SmbEndpoint(location.host, shareName, location.port), credentials)
                Generation(key, location, share)
            } catch (error: Exception) {
                throw SmbStatusMapper.mapConnect(error, endpoint, shareName)
            }
        }

        log(TAG, INFO) { "Connected to $endpoint, share $shareName (credential generation ${key.credentialVersion})" }

        var redundant: Generation? = null
        var displaced: Generation? = null
        val leased = try {
            lock.withLock {
                // The endpoint check matters as much as in acquire(): a caller that connected to the old
                // endpoint may publish while an edited location is already being connected to.
                val existing = generations[key]?.takeIf {
                    !it.stale &&
                        it.share.connected &&
                        it.location.hasSameEndpoint(location)
                }
                when {
                    // Evicted while this session was connecting, e.g. because its credential was forgotten
                    epochOf(location.id) != epoch -> {
                        log(TAG, INFO) { "Dropping session to $endpoint, its location was evicted" }
                        redundant = fresh
                        null
                    }

                    existing != null -> {
                        // Raced another caller onto the same endpoint, keep theirs
                        redundant = fresh
                        existing.takeIf { lease(it) }
                    }

                    else -> {
                        displaced = generations.remove(key)
                        generations[key] = fresh
                        fresh.takeIf { lease(it) }
                    }
                }
            }
        } catch (error: Throwable) {
            closeQuietly(fresh)
            throw error
        }
        redundant?.let { closeQuietly(it) }
        displaced?.let { markStale(it) }
        return leased
    }

    /**
     * Resolves the credential [location] signs in with and wipes it once [block] returns. A resolve
     * failure, e.g. a forgotten credential, propagates as is.
     */
    private suspend fun <R> withCredentials(location: SmbLocation, block: suspend (SmbCredentials) -> R): R {
        val credential = when (location.authType) {
            SmbLocation.AuthType.GUEST -> null
            SmbLocation.AuthType.PASSWORD -> credentialStore.resolve(location)
        }
        try {
            val credentials = when (credential) {
                null -> SmbCredentials.Guest
                else -> SmbCredentials.Password(credential.username, credential.password, credential.domain.orEmpty())
            }
            return block(credentials)
        } finally {
            credential?.wipe()
        }
    }

    /**
     * The shares a server entry's root shows, sorted by name. Asked fresh every time, over a connection
     * of its own that is closed again before this returns.
     */
    suspend fun listShares(locationId: Uuid): List<SmbShareInfo> {
        requirePro()
        val location = locationManager.get(locationId)
            ?: throw SmbUnreachableException(locationId.toString())
        val endpoint = location.endpointLabel

        val shares = withCredentials(location) { credentials ->
            try {
                clientFactory.createLister().listShares(SmbServer(location.host, location.port), credentials)
            } catch (error: Exception) {
                throw SmbStatusMapper.mapListShares(error, endpoint)
            }
        }
        return shares
            .filter { it.isBrowsable() }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** Everything the session is bound to that [Key] does not cover. */
    private fun SmbLocation.hasSameEndpoint(other: SmbLocation): Boolean = host == other.host &&
        port == other.port &&
        share == other.share &&
        basePath == other.basePath &&
        domain == other.domain

    private fun epochOf(locationId: Uuid): Long = closeEpoch + (evictionEpochs[locationId] ?: 0L)

    /** Drops every generation of a location, of all its shares, e.g. after its credential changed. */
    suspend fun evict(locationId: Uuid) {
        val dropped = lock.withLock {
            evictionEpochs[locationId] = (evictionEpochs[locationId] ?: 0L) + 1
            generations.keys
                .filter { it.locationId == locationId }
                .toList()
                .mapNotNull { generations.remove(it) }
        }
        if (dropped.isNotEmpty()) log(TAG) { "Evicting ${dropped.size} generation(s) of $locationId" }
        dropped.forEach { markStale(it) }
    }

    /**
     * Drops every session, e.g. when the last user of the gateway lets go. The pool itself stays
     * usable: the next operation reconnects instead of failing for the rest of the process.
     */
    suspend fun close() {
        val dropped = lock.withLock {
            closeEpoch++
            generations.values.toList().also { generations.clear() }
        }
        dropped.forEach { markStale(it) }
    }

    /** @return whether any generation is left. Internal so the idle policy can be tested. */
    internal suspend fun trimIdle(now: Long = Clock.System.now().toEpochMilliseconds()): Boolean {
        val dropped = mutableListOf<Generation>()
        val remaining = lock.withLock {
            generations.entries
                .filter { (_, gen) ->
                    synchronized(gen) { gen.leases == 0 && now - gen.idleSince > IDLE_TIMEOUT.inWholeMilliseconds }
                }
                .map { it.key }
                .forEach { key -> generations.remove(key)?.let { dropped.add(it) } }
            generations.isNotEmpty()
        }
        dropped.forEach { closeQuietly(it) }
        return remaining
    }

    /** Called from stream/handle close, which cannot suspend. */
    private fun release(generation: Generation) = synchronized(generation) {
        generation.leases--
        generation.idleSince = Clock.System.now().toEpochMilliseconds()
        if (generation.leases <= 0 && generation.stale) closeQuietly(generation)
    }

    private fun markStale(generation: Generation) = synchronized(generation) {
        generation.stale = true
        if (generation.leases <= 0) closeQuietly(generation)
    }

    private fun closeQuietly(generation: Generation) {
        log(TAG, VERBOSE) { "Closing session for ${generation.location.endpointLabel}" }
        runCatching { generation.share.disconnect() }
    }

    companion object {
        val TAG = logTag("SMB", "ConnectionPool")

        private val IDLE_TIMEOUT = 60.seconds
        private val IDLE_CHECK_INTERVAL = 30.seconds
        private const val CONNECT_ATTEMPTS = 3

    }
}
