package eu.darken.butler.common.files.operations

import eu.darken.butler.common.ca.toCaString
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.APath
import eu.darken.butler.common.files.APathLookup
import eu.darken.butler.common.files.Existence
import eu.darken.butler.common.files.FileSystemOps
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.LookupOptions
import eu.darken.butler.common.files.actions.MoveAction
import eu.darken.butler.common.files.actions.PathActionIssue
import eu.darken.butler.common.files.errors.CaseOnlyRenameException
import eu.darken.butler.common.files.errors.DataKeptException
import eu.darken.butler.common.files.errors.UnknownFileTypeException
import eu.darken.butler.common.files.errors.WriteException
import eu.darken.butler.common.files.local.routing.AccessIntent
import eu.darken.butler.common.files.local.routing.BatchEligibility
import eu.darken.butler.common.files.local.routing.BatchEligibilityRequest
import eu.darken.butler.common.files.local.routing.BatchOperation
import eu.darken.butler.common.files.local.routing.OwnershipFixup
import eu.darken.butler.common.files.local.routing.OwnershipNormalizationException
import eu.darken.butler.common.files.local.routing.OwnershipNormalizer
import eu.darken.butler.common.files.local.routing.Route
import eu.darken.butler.common.files.local.routing.RoutedLocalFileSystemOps
import eu.darken.butler.common.files.local.routing.ensurePlannedForIntent
import eu.darken.butler.common.files.local.routing.lookupForIntent
import eu.darken.butler.common.files.local.routing.unknownLookupOrNull
import eu.darken.butler.common.files.local.operations.core.PathOperationIssueResolver
import eu.darken.butler.common.files.local.operations.core.PathOperationProgressTracker
import eu.darken.butler.common.files.metadata.FileType
import eu.darken.butler.common.io.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import eu.darken.butler.common.files.MoveOutcome
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

/**
 * Generic move operation that works with any path type.
 *
 * Move is similar to copy but with two key differences:
 * 1. Source files are deleted after successful transfer
 * 2. Source directories are cleaned up (deleted) after all children are moved
 *
 * The operation attempts to use platform-specific atomic move operations where
 * possible (e.g., LocalPath uses Files.move() with ATOMIC_MOVE), falling back
 * to copy+delete when atomic move is not available (e.g., across file systems).
 *
 * ## Algorithm
 *
 * 1. **Scan Phase**: Walk source tree, calculate total size
 * 2. **Transfer Phase**: Move files using TransferStrategy (may be atomic or copy+delete)
 * 3. **Cleanup Phase**: Delete source directories in post-order (children first)
 * 4. **Progress Reporting**: Report progress with throttling
 * 5. **Conflict Resolution**: Handle conflicts via user callback
 *
 * ## Same-Type vs Cross-Type Operations
 *
 * Supports both same-type (SP=DP) and cross-type (SP≠DP) operations:
 * - **Same-type**: SP=DP (e.g., LocalPath → LocalPath)
 *   - sourceOps and destOps are the same instance
 *   - Used within individual gateways (e.g., LocalGateway)
 * - **Cross-type**: SP≠DP (e.g., SAFPath → LocalPath)
 *   - sourceOps and destOps are different instances
 *   - Used in GatewaySwitch for cross-gateway operations
 *
 * @param SP The source path type (LocalPath, SAFPath, etc.)
 * @param SPL The source path lookup type (LocalPathLookup, SAFPathLookup, etc.)
 * @param DP The destination path type (LocalPath, SAFPath, etc.)
 * @param DPL The destination path lookup type (LocalPathLookup, SAFPathLookup, etc.)
 */
internal class GenericPathMove<
    SP : APath<SP>, SPL : APathLookup<SP>,  // Source types
    DP : APath<DP>, DPL : APathLookup<DP>   // Destination types
    >(
    private val sources: Collection<SP>,
    private val destination: DP,
    private val sourceOps: FileSystemOps<SP, SPL>,
    private val destOps: FileSystemOps<DP, DPL>,
    private val strategy: TransferStrategy<SP, SPL, DP, DPL>,
    private val options: TransferStrategy.Options,
    private val onIssue: (suspend (PathActionIssue) -> PathActionIssue.Resolution)?,
    progressClock: Clock = Clock.System,
) {

    private val moved = linkedSetOf<Pair<SPL, APathLookup<DP>>>()
    private val skipped = linkedSetOf<SPL>()
    private var totalBytesTransferred = 0L

    // Last values an Active state actually carried, so the terminal report can skip a no-op emission
    private var lastEmittedItems = -1
    private var lastEmittedProcessed = -1L
    private var lastEmittedAccounted = -1L

    // Shared components
    private val progressTracker = PathOperationProgressTracker(clock = progressClock)
    private val issueResolver = PathOperationIssueResolver(onIssue)
    private val errorHandler = TransferErrorHandler()
    private val pathCalculator = TransferPathCalculator()
    private val conflictResolver = TransferConflictResolver<SP, SPL, DP, DPL>(
        destOps = destOps,
        issueResolver = issueResolver,
        progressTracker = progressTracker,
        tag = TAG
    )
    private val ownershipNormalizer = OwnershipNormalizer()

    init {
        log(TAG, INFO) {
            "GenericPathMove init: sources=${sources.size}, options=$options, onIssue=${onIssue != null}"
        }
    }

    // Track directories for cleanup
    private val sourceDirectories = ArrayDeque<SP>() // Post-order for deletion
    private val sourceDirectoryLookups = mutableMapOf<SP, SPL>()
    private val skippedSourceDirs = mutableSetOf<SP>()
    private val renamedSourceDirs = mutableMapOf<SP, DP>()

    // Scan tracking
    private var scanItemsRemaining = 0
    private val completedScans = mutableSetOf<SP>()
    // A source only ever contributes to the totals once, however often a failed scan is retried
    private val registeredScans = mutableSetOf<SP>()

    // Destination state
    private var destinationExistedAsDirectory = false

    // Off once an exact-target move found its destination taken: a child folder moved atomically during
    // the scan would land in the existing destination before the user has answered that conflict
    private var atomicSubtreeMoves = options.attemptAtomicMove

    // Staging files a failed attempt kept per source, because it could not rule out that they hold
    // the only copy of the data
    private val retainedStaging = mutableMapOf<SP, MutableList<DP>>()

    // Work queue for processing operations
    private var workQueue = ArrayDeque<WorkItem>()

    /**
     * Sealed hierarchy of work items for the move queue.
     */
    private sealed class WorkItem {
        /**
         * Scan a source path and queue children for moving.
         *
         * @param source The path to scan
         * @param topLevelSource The top-level source (for path calculations)
         */
        data class ScanSource<SP : APath<SP>>(
            val source: SP,
            val topLevelSource: SP,
        ) : WorkItem()

        /**
         * Move a file to destination.
         *
         * @param sourceLookup Source file metadata
         * @param destination Destination path
         * @param topLevelSource Top-level source (for error reporting)
         * @param stagedOverwrite Overwrite authorized for an existing destination: transfer into a
         *                        staging sibling and swap it in, never delete before the transfer
         */
        data class MoveFile<SP : APath<SP>, SPL : APathLookup<SP>, DP : APath<DP>>(
            val sourceLookup: SPL,
            val destination: DP,
            val topLevelSource: SP,
            val stagedOverwrite: Boolean = false,
        ) : WorkItem()

        /**
         * Create a directory at destination.
         *
         * @param sourceLookup Source directory metadata
         * @param destination Destination path
         * @param topLevelSource Top-level source (for error reporting)
         */
        data class CreateDirectory<SP : APath<SP>, SPL : APathLookup<SP>, DP : APath<DP>>(
            val sourceLookup: SPL,
            val destination: DP,
            val topLevelSource: SP,
        ) : WorkItem()

        /**
         * Move a proven-safe local subtree inside one IPC backend.
         */
        data class BatchMoveSubtree<SP : APath<SP>, SPL : APathLookup<SP>, DP : APath<DP>>(
            val sourceLookup: SPL,
            val destination: DP,
            val topLevelSource: SP,
            val sourceRoute: Route,
            val ownershipFixup: OwnershipFixup,
        ) : WorkItem()

        /**
         * Resolve a path conflict (file/directory already exists at destination).
         *
         * @param sourceLookup Source metadata
         * @param destination Destination path
         * @param destLookup Destination metadata (existing file/dir)
         * @param originalItem The original work item that triggered this conflict
         */
        data class ResolveConflict<SP : APath<SP>, SPL : APathLookup<SP>, DP : APath<DP>, DPL : APathLookup<DP>>(
            val sourceLookup: SPL,
            val destination: DP,
            val destLookup: DPL,
            val originalItem: WorkItem,
        ) : WorkItem()
    }

    private sealed class AtomicMoveResult<DP : APath<DP>, DPL : APathLookup<DP>> {
        data class Success<DP : APath<DP>, DPL : APathLookup<DP>>(
            val destLookup: DPL
        ) : AtomicMoveResult<DP, DPL>()

        data class NotSupported<DP : APath<DP>, DPL : APathLookup<DP>>(
            val reason: String
        ) : AtomicMoveResult<DP, DPL>()
    }

    /**
     * Attempt atomic directory move before scanning children.
     *
     * This optimization moves entire directory trees in a single operation when supported,
     * avoiding the need to scan and move children individually.
     *
     * @return AtomicMoveResult.Success if atomic move succeeded, NotSupported if fallback needed
     */
    private suspend fun tryAtomicMove(
        sourceLookup: SPL,
        destination: DP
    ): AtomicMoveResult<DP, DPL> {
        // Only attempt atomic move if source and dest are same type (required for atomic)
        if (sourceOps != destOps) {
            return AtomicMoveResult.NotSupported("Cross-gateway move")
        }

        // Attempt atomic move via FileSystemOps; failures with possible side effects propagate as exceptions
        @Suppress("UNCHECKED_CAST")
        val outcome = (sourceOps as FileSystemOps<DP, DPL>).move(
            sourceLookup.lookedUp as DP,
            destination
        )

        return when (outcome) {
            is MoveOutcome.Moved -> {
                // Lookup moved directory to get metadata
                val destLookup = destOps.lookup(destination, LookupOptions.BASE)

                log(TAG, INFO) {
                    "Atomic directory move succeeded: ${sourceLookup.lookedUp} -> $destination"
                }

                AtomicMoveResult.Success(destLookup)
            }

            is MoveOutcome.NotSupported -> AtomicMoveResult.NotSupported(outcome.reason)
        }
    }

    /** How a single-source move to a sibling whose name differs only in letter case is carried out. */
    private sealed interface CaseOnlyRename<out P> {
        /** The destination is absent or a separate entry, the regular flow handles it. */
        data class Regular(val reason: String) : CaseOnlyRename<Nothing>

        /** The destination name resolves to the source itself, see [renameCaseOnly]. */
        data class SourceAlias<P>(val parent: P) : CaseOnlyRename<P>

        /** The listing shows neither case, or the rename needs steps this storage is not trusted with. */
        data class Unsupported(val reason: String) : CaseOnlyRename<Nothing>

        /** Storage access failed while telling the two apart, [cause] is the failure if there was one. */
        data class Undetermined(val reason: String, val cause: Throwable?) : CaseOnlyRename<Nothing>
    }

    /**
     * Null unless this is a single source moved to a sibling that differs only in letter case. The
     * destination counts as a separate entry only if a listing holds both spellings: a case-insensitive
     * mount answers the lookup with the source itself, and an UNKNOWN lookup does not mean absent.
     */
    private suspend fun classifyCaseOnlyRename(destLookup: DPL): CaseOnlyRename<DP>? {
        val source = sources.singleOrNull() ?: return null
        val parent = destination.parent ?: return null
        if (parent != source.parent) return null
        if (source.name == destination.name || !source.name.equals(destination.name, ignoreCase = true)) return null

        if (destLookup.fileType == FileType.UNKNOWN) {
            val existence = try {
                destOps.existsStrict(destination)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return CaseOnlyRename.Undetermined("existence check failed", e)
            }
            when (existence) {
                Existence.ABSENT -> return CaseOnlyRename.Regular("destination absent")
                Existence.UNKNOWN -> return CaseOnlyRename.Undetermined("destination existence unknown", null)
                Existence.PRESENT -> Unit
            }
        }

        val siblings = try {
            destOps.listFiles(parent).map { it.name }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return CaseOnlyRename.Undetermined("could not list $parent", e)
        }
        val sourceListed = source.name in siblings
        val destinationListed = destination.name in siblings
        return when {
            sourceListed && destinationListed -> CaseOnlyRename.Regular("both spellings listed")
            sourceListed && source is LocalPath && destination is LocalPath -> CaseOnlyRename.SourceAlias(parent)
            sourceListed -> CaseOnlyRename.Unsupported("destination resolves to the source")
            destinationListed -> CaseOnlyRename.Unsupported("only the destination spelling is listed")
            else -> CaseOnlyRename.Unsupported("neither spelling is listed")
        }
    }

    /**
     * `a.txt` to `A.txt` on a case-insensitive local mount such as shared storage, where [parent]'s
     * listing holds the source's spelling but not the requested one: the destination lookup finds the
     * source itself, so a file would conflict with itself and a folder would be moved into itself.
     *
     * Goes through a hidden sibling, a direct rename is not guaranteed to change the case.
     */
    private suspend fun renameCaseOnly(parent: DP) {
        val source = sources.single()
        @Suppress("UNCHECKED_CAST")
        val target = destination as SP
        val sourceLookup = sourceOps.lookup(source, LookupOptions.BASE)
        val aside = caseRenameSiblingFor(parent)
        val message = "Could not rename ${source.name} to ${target.name}"

        withContext(NonCancellable) {
            val outcome = try {
                sourceOps.move(source, aside)
            } catch (e: Exception) {
                when (sourceOps.existsStrict(aside)) {
                    Existence.PRESENT -> MoveOutcome.Moved
                    Existence.ABSENT -> throw e
                    Existence.UNKNOWN -> throw DataKeptException(
                        "$message, it is either still ${source.name} or ${aside.name}",
                        source,
                        DataKeptException.Recovery.Uncertain(original = null, newData = aside.name),
                        e,
                    )
                }
            }
            // The regular flow would take the source for an existing destination and move a folder into itself
            if (outcome is MoveOutcome.NotSupported) throw WriteException("$message: ${outcome.reason}", source)
            completeCaseOnlyRename(source, aside, target, parent, message)
        }

        moved.add(sourceLookup to destOps.lookup(destination, LookupOptions.BASE))
        if (sourceLookup.fileType != FileType.DIRECTORY) totalBytesTransferred += sourceLookup.size ?: 0L
        log(TAG, INFO) { "renameCaseOnly(): $source -> $destination" }
    }

    /**
     * Second half of [renameCaseOnly]: [aside] holds the source. On failure it goes back to [source]
     * when that is known to be safe, otherwise the error names [aside] as a possible location.
     */
    private suspend fun completeCaseOnlyRename(source: SP, aside: SP, target: SP, parent: DP, message: String) {
        val failure = try {
            when (val outcome = moveOutOfAside(aside, target, parent)) {
                MoveOutcome.Moved -> return
                is MoveOutcome.NotSupported -> WriteException(outcome.reason, target)
            }
        } catch (e: Exception) {
            val asideGone = sourceOps.existsStrict(aside) == Existence.ABSENT
            if (asideGone && sourceOps.existsStrict(target) == Existence.PRESENT) return
            e
        }

        val restored = sourceOps.existsStrict(aside) == Existence.PRESENT &&
            try {
                sourceOps.move(aside, source) is MoveOutcome.Moved
            } catch (e: Exception) {
                log(TAG, ERROR) { "completeCaseOnlyRename(): Restoring $source failed: ${e.asLog()}" }
                false
            }
        if (restored) throw WriteException(message, source, failure)
        throw DataKeptException(
            "$message, it is either ${aside.name} or already renamed",
            source,
            DataKeptException.Recovery.Intermediate(
                original = source.name,
                intermediate = aside.name,
                destination = target,
            ),
            failure,
        )
    }

    /**
     * Right after the first step, a case-insensitive mount can still resolve [target] to [aside] for a few
     * milliseconds, and the move refuses it as an existing destination. A listing that holds [aside] but not
     * [target] tells that apart from a real conflict.
     */
    private suspend fun moveOutOfAside(aside: SP, target: SP, parent: DP): MoveOutcome {
        var retryDelay = CASE_RENAME_ALIAS_RETRY_START
        while (true) {
            val outcome = sourceOps.move(aside, target)
            if (outcome !is MoveOutcome.NotSupported) return outcome
            if (retryDelay > CASE_RENAME_ALIAS_RETRY_MAX || !isStaleCaseAlias(aside, target, parent)) return outcome
            log(TAG, DEBUG) { "moveOutOfAside(): $target still resolves to $aside, retrying in $retryDelay" }
            delay(retryDelay)
            retryDelay *= 2
        }
    }

    private suspend fun isStaleCaseAlias(aside: SP, target: SP, parent: DP): Boolean {
        if (sourceOps.existsStrict(target) != Existence.PRESENT) return false
        val siblings = try {
            destOps.listFiles(parent).map { it.name }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "isStaleCaseAlias(): Could not list $parent: ${e.asLog()}" }
            return false
        }
        return aside.name in siblings && siblings.none { it.equals(target.name, ignoreCase = true) }
    }

    /**
     * Renaming `a.txt` to `A.txt` in the same folder only targets a different entry if the listing has
     * an `A.txt` of its own. Otherwise the destination is the source under another spelling, and an
     * exact target would make the source conflict with itself.
     */
    private suspend fun usesExactTarget(): Boolean {
        if (!options.exactTarget) return false
        val source = sources.singleOrNull() ?: return false
        if (source.name == destination.name || !source.name.equals(destination.name, ignoreCase = true)) return true
        val sourceParent: APath<*>? = source.parent
        val parent = destination.parent?.takeIf { it == sourceParent } ?: return true

        val siblings = try {
            destOps.listFiles(parent).map { it.name }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, WARN) { "usesExactTarget(): Could not list $parent: ${e.asLog()}" }
            return false
        }
        return destination.name in siblings
    }

    private suspend fun caseRenameSiblingFor(parent: DP): SP {
        repeat(CASE_RENAME_NAME_ATTEMPTS) {
            val candidate = parent.child(".${Uuid.random().toString().take(8)}.rename")
            @Suppress("UNCHECKED_CAST")
            if (!destOps.exists(candidate)) return candidate as SP
        }
        throw WriteException("Could not find a free name to rename through", parent)
    }

    // Use channelFlow to support emissions after IPC callbacks (which use runBlocking on client side)
    fun execute(): Flow<MoveAction.State<SP, SPL, DP, DPL>> = channelFlow {
        log(TAG, DEBUG) { "execute(): Moving ${sources.size} sources to $destination" }

        // Check if destination exists and is a directory (for path calculation logic)
        val destLookup = destOps.lookupForIntent(destination, AccessIntent.Write, LookupOptions(fallbackToUnknown = true))
        destinationExistedAsDirectory = destLookup.fileType == FileType.DIRECTORY

        classifyCaseOnlyRename(destLookup)?.let { caseOnly ->
            val source = sources.single()
            log(TAG, DEBUG) { "execute(): case-only rename $source -> $destination classified as $caseOnly" }
            when (caseOnly) {
                is CaseOnlyRename.Regular -> Unit
                is CaseOnlyRename.SourceAlias -> {
                    renameCaseOnly(caseOnly.parent)
                    send(MoveAction.State.Completed(movedFiles = moved, skippedFiles = skipped, bytesMoved = totalBytesTransferred))
                    return@channelFlow
                }

                is CaseOnlyRename.Unsupported -> throw CaseOnlyRenameException(
                    path = source,
                    sourceName = source.name,
                    destinationName = destination.name,
                )

                is CaseOnlyRename.Undetermined -> throw WriteException(
                    message = "Could not tell whether ${destination.name} is ${source.name} itself: ${caseOnly.reason}",
                    path = source,
                    cause = caseOnly.cause,
                )
            }
        }

        if (destLookup.fileType != FileType.UNKNOWN && usesExactTarget()) {
            log(TAG, DEBUG) { "execute(): Exact target $destination exists, treating it as a conflict" }
            destinationExistedAsDirectory = false
            atomicSubtreeMoves = false
        }

        // Initialize work queue with scan items for all sources
        scanItemsRemaining = sources.size
        sources.forEach { source ->
            workQueue.addLast(WorkItem.ScanSource(source, source))
        }

        // Process work queue
        var lastProcessed: Pair<SPL, DP>? = null
        while (workQueue.isNotEmpty() && currentCoroutineContext().isActive) {
            when (val item = workQueue.removeFirst()) {
                is WorkItem.ScanSource<*> -> {
                    scanItemsRemaining--
                    @Suppress("UNCHECKED_CAST")
                    val childrenAdded = processScan(item as WorkItem.ScanSource<SP>) { send(it) }
                    scanItemsRemaining += childrenAdded

                    if (scanItemsRemaining == 0) {
                        val snapshot = progressTracker.createSnapshot()
                        log(TAG, DEBUG) { "Scan complete: ${snapshot.totalItems} items to move" }
                    }
                }

                is WorkItem.MoveFile<*, *, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val moveItem = item as WorkItem.MoveFile<SP, SPL, DP>
                    processMoveFile(moveItem) { send(it) }
                    lastProcessed = moveItem.sourceLookup to moveItem.destination
                }

                is WorkItem.CreateDirectory<*, *, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val dirItem = item as WorkItem.CreateDirectory<SP, SPL, DP>
                    processCreateDirectory(dirItem) { send(it) }
                    lastProcessed = dirItem.sourceLookup to dirItem.destination
                }

                is WorkItem.BatchMoveSubtree<*, *, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val batchItem = item as WorkItem.BatchMoveSubtree<SP, SPL, DP>
                    processBatchMoveSubtree(batchItem) { send(it) }
                    lastProcessed = batchItem.sourceLookup to batchItem.destination
                }

                is WorkItem.ResolveConflict<*, *, *, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val conflictItem = item as WorkItem.ResolveConflict<SP, SPL, DP, DPL>
                    processResolveConflict(conflictItem) { send(it) }
                    lastProcessed = conflictItem.sourceLookup to conflictItem.destination
                }
            }
        }

        // Cleanup phase: Delete empty source directories
        cleanupSourceDirectories()

        // Record final 100% sample before completing
        progressTracker.shouldReportProgress(force = true)
        // Completed carries no progress data, so counters that advanced past the last emission
        // (e.g. a trailing burst of skips inside the throttle window) need one last Active state
        val finalSnapshot = progressTracker.createSnapshot()
        val advanced = finalSnapshot.itemsProcessed != lastEmittedItems ||
            finalSnapshot.processedBytes != lastEmittedProcessed ||
            finalSnapshot.accountedBytes != lastEmittedAccounted
        if (advanced) lastProcessed?.let { (lookup, dest) -> reportProgress(lookup, dest) { send(it) } }

        send(
            MoveAction.State.Completed(
                movedFiles = moved,
                skippedFiles = skipped,
                bytesMoved = totalBytesTransferred
            )
        )
    }

    private suspend fun processScan(
        item: WorkItem.ScanSource<SP>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ): Int {
        log(TAG, VERBOSE) { "Scanning source: ${item.source}" }
        if (item.source in completedScans) {
            log(TAG, VERBOSE) { "Skipping already scanned source: ${item.source}" }
            return 0
        }

        val lookup = try {
            sourceOps.lookupForIntent(item.source, AccessIntent.Delete, LookupOptions.BASE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (item.source == item.topLevelSource) throw e
            val unknownLookup = sourceOps.unknownLookupOrNull(item.source, e)
            if (unknownLookup == null) {
                log(TAG, WARN) { "Child source disappeared during scan: ${item.source}" }
                return 0
            }
            handleScanError(e, unknownLookup, item)
            return 0
        }

        // Calculate destination path relative to top-level source
        val destPath = calculateDestinationPath(item.source, item.topLevelSource)
        try {
            destOps.ensurePlannedForIntent(destPath, AccessIntent.Write)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleScanError(e, lookup, item)
            return 0
        }

        when (lookup.fileType) {
            FileType.FILE, FileType.SYMBOLIC_LINK -> {
                if (registeredScans.add(item.source)) {
                    progressTracker.totalItems++
                    progressTracker.totalBytes += lookup.size ?: 0L
                }
                workQueue.addLast(WorkItem.MoveFile(lookup, destPath, item.topLevelSource))

                // Report scan progress with throttling
                if (progressTracker.shouldReportProgress()) {
                    reportScanProgress(lookup, emit)
                }

                completedScans.add(item.source)
                return 0
            }

            FileType.DIRECTORY -> {
                if (registeredScans.add(item.source)) {
                    progressTracker.totalItems++
                    progressTracker.totalBytes += lookup.size ?: 0L
                }

                // Report scan progress with throttling
                if (progressTracker.shouldReportProgress()) {
                    reportScanProgress(lookup, emit)
                }

                createBatchMoveSubtreeOrNull(lookup, item.source, destPath, item.topLevelSource)?.let {
                    workQueue.addLast(it)
                    completedScans.add(item.source)
                    return 0
                }

                // Try atomic directory move FIRST if enabled (optimization)
                if (atomicSubtreeMoves) {
                    // Check for destination conflicts BEFORE attempting atomic move
                    val destLookup = destOps.lookup(destPath, LookupOptions.BASE.copy(fallbackToUnknown = true))
                    if (destLookup.fileType != FileType.UNKNOWN) {
                        // Destination exists - can't do atomic move, fall through to recursive pattern
                        log(TAG, DEBUG) {
                            "Destination exists, skipping atomic move: $destPath (will handle via normal conflict resolution)"
                        }
                    } else {
                        // Check if parent directory exists before attempting atomic move
                        // This prevents NoSuchFileException when processing nested directories
                        // during recursive fallback (parent CreateDirectory is queued but not yet executed)
                        val destParent = destPath.parent
                        val parentExists = if (destParent != null) {
                            val parentLookup =
                                destOps.lookup(destParent, LookupOptions.BASE.copy(fallbackToUnknown = true))
                            parentLookup.fileType == FileType.DIRECTORY
                        } else true

                        if (!parentExists) {
                            // Parent doesn't exist - skip atomic move, use recursive pattern
                            log(TAG, DEBUG) {
                                "Parent directory doesn't exist at destination, using recursive pattern"
                            }
                            // Fall through to recursive pattern below
                        } else {
                            // Destination doesn't exist, parent exists - try atomic move
                            when (val atomicMoveResult = tryAtomicMove(lookup, destPath)) {
                                is AtomicMoveResult.Success -> {
                                    // Atomic move succeeded - moved in one operation
                                    moved.add(lookup to atomicMoveResult.destLookup)
                                    progressTracker.skipItem(lookup.size ?: 0L)

                                    // Report progress
                                    if (progressTracker.shouldReportProgress()) {
                                        reportProgress(lookup, destPath, emit)
                                    }

                                    log(TAG, DEBUG) {
                                        "Atomic move complete: ${item.source} -> $destPath (skipped child scan)"
                                    }

                                    completedScans.add(item.source)
                                    return 0  // No children to process
                                }

                                is AtomicMoveResult.NotSupported -> {
                                    // Atomic move not supported - fall back to recursive strategy
                                    log(TAG, DEBUG) {
                                        "Atomic move not supported: ${atomicMoveResult.reason}, using recursive pattern"
                                    }
                                    // Fall through to recursive pattern below
                                }
                            }
                        }
                    }
                }

                // Recursive pattern: scan children, queue directory creation
                // Add directory to cleanup queue (post-order)
                sourceDirectories.addFirst(item.source)
                sourceDirectoryLookups[item.source] = lookup

                // List and queue children
                var childrenFound = 0
                try {
                    val children = sourceOps.listFiles(item.source)
                    children.forEach { child ->
                        workQueue.addFirst(WorkItem.ScanSource(child, item.topLevelSource))
                        childrenFound++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    handleScanError(e, lookup, item)
                    return 0
                }

                // Only queue CreateDirectory AFTER successfully scanning children
                // This prevents duplicate directory creation when scan errors are retried
                workQueue.addLast(WorkItem.CreateDirectory(lookup, destPath, item.topLevelSource))

                completedScans.add(item.source)
                return childrenFound
            }

            FileType.UNKNOWN -> throw UnknownFileTypeException(lookup)
        }
    }

    private suspend fun createBatchMoveSubtreeOrNull(
        sourceLookup: SPL,
        source: SP,
        destination: DP,
        topLevelSource: SP,
    ): WorkItem.BatchMoveSubtree<SP, SPL, DP>? {
        val sourcePath = sourceLookup.lookedUp as? LocalPath ?: return null
        if (sourceLookup.lookedUp != source) return null
        val destinationPath = destination as? LocalPath ?: return null
        val routedSourceOps = sourceOps as? RoutedLocalFileSystemOps ?: return null
        val routedDestOps = destOps as? RoutedLocalFileSystemOps ?: return null

        val sourceRoute = routedSourceOps.routeFor(sourcePath, AccessIntent.Delete)
        val destinationRoute = routedDestOps.routeFor(destinationPath, AccessIntent.Write)
        val eligibility = routedSourceOps.batchEligibility(
            BatchEligibilityRequest(
                operation = BatchOperation.MOVE,
                sourceRoot = sourcePath,
                sourceIntent = AccessIntent.Delete,
                destinationRoot = destinationPath,
                destinationIntent = AccessIntent.Write,
                sourceRoute = sourceRoute,
                destinationRoute = destinationRoute,
                options = moveActionOptions(),
            )
        )

        return when (eligibility) {
            is BatchEligibility.Eligible -> WorkItem.BatchMoveSubtree(
                sourceLookup = sourceLookup,
                destination = destination,
                topLevelSource = topLevelSource,
                sourceRoute = sourceRoute,
                ownershipFixup = eligibility.ownershipFixup,
            )

            is BatchEligibility.Ineligible -> null
        }
    }

    private suspend fun processMoveFile(
        item: WorkItem.MoveFile<SP, SPL, DP>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        // Skip if parent directory was skipped
        if (isDescendantOfSkippedDir(item.sourceLookup.lookedUp)) {
            log(TAG, VERBOSE) { "Skipping file - parent directory was skipped" }
            skipped.add(item.sourceLookup)
            progressTracker.skipItem(item.sourceLookup.size ?: 0L)
            reportItemProgress(item.sourceLookup, item.destination, emit)
            return
        }

        val adjustedDest = adjustDestinationForRenames(item.destination, item.sourceLookup.lookedUp)

        log(TAG, VERBOSE) { "Moving file: ${item.sourceLookup.lookedUp} -> $adjustedDest" }

        // Check for conflicts - a staged overwrite is the answer to one, not a fresh one
        if (!item.stagedOverwrite) {
            val destLookup = destOps.lookup(adjustedDest, LookupOptions.BASE.copy(fallbackToUnknown = true))
            if (destLookup.fileType != FileType.UNKNOWN) {
                handleFileConflict(item, adjustedDest, destLookup)
                reportItemProgress(item.sourceLookup, adjustedDest, emit)
                return
            }
        }

        // Move file (strategy handles whether it's atomic or copy+delete)
        // Only start tracking if not already started (handles retry case)
        if (progressTracker.currentFileSize == 0L) {
            progressTracker.startFile(item.sourceLookup.size ?: 0L)
        }

        var staging: DP? = null
        // The strategy deletes the source as part of a successful transfer, so from that point the
        // staging file can hold the only copy of the data and must survive a failing commit.
        var transferred = false
        try {
            staging = if (item.stagedOverwrite) StagedReplace.stagingPathFor(adjustedDest, destOps) else null

            val result = strategy.transferFile(
                sourceLookup = item.sourceLookup,
                destination = staging ?: adjustedDest,
                sourceOps = sourceOps,
                destOps = destOps,
                options = options,
                onProgress = { bytes ->
                    progressTracker.updateFileProgress(bytes)
                    if (progressTracker.shouldReportProgress()) {
                        reportProgress(item.sourceLookup, adjustedDest, emit)
                    }
                }
            )

            when (result) {
                is TransferStrategy.TransferResult.Success -> {
                    transferred = true
                    val destLookup = if (staging != null) {
                        StagedReplace.commit(staging, adjustedDest, destOps)
                        destOps.lookup(adjustedDest, LookupOptions.BASE)
                    } else {
                        // Use destinationLookup from result if available, otherwise lookup
                        result.destinationLookup ?: destOps.lookup(result.destination, LookupOptions.BASE)
                    }
                    moved.add(item.sourceLookup to destLookup)
                    totalBytesTransferred += result.bytesTransferred
                    progressTracker.completeFile()
                    progressTracker.completeItem()
                    discardRetainedStaging(item.sourceLookup.lookedUp)
                }

                is TransferStrategy.TransferResult.Skipped -> {
                    staging?.let { StagedReplace.discard(it, destOps) }
                    skipped.add(item.sourceLookup)
                    progressTracker.skipItem(item.sourceLookup.size ?: 0L)
                }
            }

            // Force final progress report
            if (progressTracker.shouldReportProgress(force = true)) {
                reportProgress(item.sourceLookup, adjustedDest, emit)
            }
        } catch (e: CancellationException) {
            val stagingPath = staging
            if (stagingPath != null && !transferred) {
                when (probeSourceExistence(item)) {
                    Existence.PRESENT -> StagedReplace.discard(stagingPath, destOps)
                    // An absent source does not imply a written staging file, so it has to answer
                    // for itself before the destination is cleared for it.
                    Existence.ABSENT -> if (probeStagingExistence(stagingPath) == Existence.PRESENT) {
                        commitOrphanedStaging(stagingPath, adjustedDest)
                    }
                    // Neither a deleted nor an unreachable source is ruled out, so the staging file
                    // stays: it can be the only copy of the data.
                    Existence.UNKNOWN -> Unit
                }
            }
            throw e
        } catch (e: Exception) {
            val sourceExistence = probeSourceExistence(item)
            var error: Exception = e
            val stagingPath = staging
            if (stagingPath != null && !transferred) {
                when (sourceExistence) {
                    // Every move strategy removes the source only once the staging copy is complete
                    // (a rename is atomic, copy+delete deletes after success), so a provably absent
                    // source plus a staging file that is provably there means the staging file holds
                    // all of the data. Leaving it behind the hidden name would hand the user the old
                    // content plus an invisible file. Without that second answer nothing on the
                    // destination side is touched and the original exception is what surfaces - it
                    // is the only one that knows where the data went.
                    Existence.ABSENT -> if (probeStagingExistence(stagingPath) == Existence.PRESENT) {
                        error = try {
                            StagedReplace.commit(stagingPath, adjustedDest, destOps)
                            WriteException(
                                "Could not move to $adjustedDest, the data was recovered from ${stagingPath.name}",
                                adjustedDest,
                                e,
                            )
                        } catch (commitError: Exception) {
                            retainStaging(item.sourceLookup.lookedUp, stagingPath)
                            DataKeptException(
                                "Could not move to ${adjustedDest.name}, data kept as ${stagingPath.name}",
                                adjustedDest,
                                DataKeptException.Recovery.NewData(stagingPath.name),
                                commitError,
                            )
                        }
                    }

                    // An unanswerable probe means the source may well be intact, which makes the
                    // staging file a truncated partial rather than kept data.
                    Existence.UNKNOWN -> {
                        retainStaging(item.sourceLookup.lookedUp, stagingPath)
                        error = DataKeptException(
                            "Could not move to ${adjustedDest.name}, could not check whether " +
                                "${item.sourceLookup.lookedUp.name} is still there, " +
                                "an incomplete copy may remain as ${stagingPath.name}",
                            adjustedDest,
                            DataKeptException.Recovery.MaybePartial(
                                source = item.sourceLookup.lookedUp.name,
                                partial = stagingPath.name,
                            ),
                            e,
                        )
                    }

                    Existence.PRESENT -> StagedReplace.discard(stagingPath, destOps)
                }
            }
            handleMoveError(error, item, canRetry = sourceExistence != Existence.ABSENT)
            reportItemProgress(item.sourceLookup, adjustedDest, emit)
        }
    }

    /**
     * Swap [staging] in for [destination] on a failure path, where it is the only copy of the data
     * left. A failure here keeps the file: the paths it holds are named by [StagedReplace.commit].
     */
    private suspend fun commitOrphanedStaging(staging: DP, destination: DP) {
        try {
            StagedReplace.commit(staging, destination, destOps)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TAG, ERROR) { "Could not swap $staging in for $destination: $e" }
        }
    }

    private fun retainStaging(source: SP, staging: DP) {
        retainedStaging.getOrPut(source) { mutableListOf() }.add(staging)
    }

    /**
     * A later attempt that succeeded transferred from the source, so the source was there and the
     * staging files an earlier attempt could not account for are not the last copy of anything.
     */
    private suspend fun discardRetainedStaging(source: SP) {
        val retained = retainedStaging.remove(source) ?: return
        retained.forEach { StagedReplace.discard(it, destOps) }
    }

    /**
     * Discarding a staging file needs [Existence.PRESENT]: a move strategy deletes the source as
     * part of its transfer, and neither [Existence.ABSENT], [Existence.UNKNOWN] nor a failing probe
     * rules out that it already did. Offering a retry only needs a non-[Existence.ABSENT] answer, a
     * retry that fails again loses nothing. A failing probe answers [Existence.UNKNOWN], the same as
     * a gateway that cannot tell.
     */
    private suspend fun probeSourceExistence(item: WorkItem.MoveFile<SP, SPL, DP>): Existence =
        withContext(NonCancellable) {
            runCatching {
                sourceOps.existsStrict(item.sourceLookup.lookedUp)
            }.getOrDefault(Existence.UNKNOWN)
        }

    /**
     * Swapping a staging file in needs [Existence.PRESENT]: a gone source name does not imply that
     * anything was written, because a two-step move renames the source to the staging basename in
     * its own folder before the destination side is touched at all. Committing a staging file that
     * is not there renames the user's existing destination aside and only then finds out. A failing
     * probe answers [Existence.UNKNOWN], the same as a gateway that cannot tell.
     */
    private suspend fun probeStagingExistence(staging: DP): Existence =
        withContext(NonCancellable) {
            runCatching { destOps.existsStrict(staging) }.getOrDefault(Existence.UNKNOWN)
        }

    private suspend fun processCreateDirectory(
        item: WorkItem.CreateDirectory<SP, SPL, DP>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        if (isDescendantOfSkippedDir(item.sourceLookup.lookedUp)) {
            log(TAG, VERBOSE) { "Skipping directory - parent was skipped" }
            skipped.add(item.sourceLookup)
            skippedSourceDirs.add(item.sourceLookup.lookedUp)
            progressTracker.skipItem(item.sourceLookup.size ?: 0L)
            reportItemProgress(item.sourceLookup, item.destination, emit)
            return
        }

        val adjustedDest = adjustDestinationForRenames(item.destination, item.sourceLookup.lookedUp)

        log(TAG, VERBOSE) { "Creating directory: ${item.sourceLookup.lookedUp} -> $adjustedDest" }

        // Check for conflicts
        val destLookup = destOps.lookup(adjustedDest, LookupOptions.BASE.copy(fallbackToUnknown = true))
        if (destLookup.fileType != FileType.UNKNOWN) {
            handleDirectoryConflict(item, adjustedDest, destLookup)
            reportItemProgress(item.sourceLookup, adjustedDest, emit)
            return
        }

        // Create directory
        try {
            val result = strategy.createDirectory(
                sourceLookup = item.sourceLookup,
                destination = adjustedDest,
                sourceOps = sourceOps,
                destOps = destOps,
                options = options
            )

            when (result) {
                is TransferStrategy.TransferResult.Success -> {
                    // Use destinationLookup from result if available, otherwise lookup
                    val destLookup = result.destinationLookup
                        ?: destOps.lookup(result.destination, LookupOptions.BASE)
                    moved.add(item.sourceLookup to destLookup)
                    totalBytesTransferred += result.bytesTransferred
                    progressTracker.skipItem(item.sourceLookup.size ?: 0L)
                }

                is TransferStrategy.TransferResult.Skipped -> {
                    skipped.add(item.sourceLookup)
                    progressTracker.skipItem(item.sourceLookup.size ?: 0L)
                }
            }

            reportItemProgress(item.sourceLookup, adjustedDest, emit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleDirectoryError(e, item)
            reportItemProgress(item.sourceLookup, adjustedDest, emit)
        }
    }

    private suspend fun processBatchMoveSubtree(
        item: WorkItem.BatchMoveSubtree<SP, SPL, DP>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        if (isDescendantOfSkippedDir(item.sourceLookup.lookedUp)) {
            log(TAG, VERBOSE) { "Skipping batch subtree - parent was skipped" }
            skipped.add(item.sourceLookup)
            skippedSourceDirs.add(item.sourceLookup.lookedUp)
            progressTracker.skipItem(item.sourceLookup.size ?: 0L)
            reportItemProgress(item.sourceLookup, item.destination, emit)
            return
        }

        val sourceRoot = item.sourceLookup.lookedUp as? LocalPath
            ?: error("BatchMoveSubtree must have LocalPath source")
        val destinationRoot = adjustDestinationForRenames(item.destination, item.sourceLookup.lookedUp) as? LocalPath
            ?: error("BatchMoveSubtree must have LocalPath destination")
        val batch = item.sourceRoute.batch ?: run {
            handleBatchMoveError(IllegalStateException("Batch API unavailable for ${item.sourceRoute.mode}"), item)
            return
        }

        var forwardedBatchProgress = false
        var batchStarted = false
        try {
            ensureBatchDestinationParent(destinationRoot)
            ensureBatchDestinationAbsent(destinationRoot)
            batchStarted = true
            batch.moveSubtreeExact(
                sourceRoot = sourceRoot,
                destinationRoot = destinationRoot,
                options = moveActionOptions(),
                onIssue = onIssue,
            ).collect { state ->
                when (state) {
                    is MoveAction.State.Active -> {
                        emitBatchProgress(state, emit)
                        forwardedBatchProgress = true
                    }

                    is MoveAction.State.Completed -> {
                        @Suppress("UNCHECKED_CAST")
                        moved.addAll(state.movedFiles as Set<Pair<SPL, APathLookup<DP>>>)
                        @Suppress("UNCHECKED_CAST")
                        skipped.addAll(state.skippedFiles as Set<SPL>)
                        totalBytesTransferred += state.bytesMoved
                        try {
                            normalizeOwnershipIfNeeded(item.ownershipFixup, destinationRoot, item.sourceRoute)
                            // Only the subtree root is in totalBytes, its children were never scanned
                            progressTracker.skipItem(item.sourceLookup.size ?: 0L)
                            // The forwarded batch state is the newest progress the UI has, and it carries the
                            // nested operation's history. Adopt the tracker's counters as emitted so the
                            // terminal state check doesn't overwrite it with our own coarser progress.
                            if (forwardedBatchProgress) {
                                val snapshot = progressTracker.createSnapshot()
                                lastEmittedItems = snapshot.itemsProcessed
                                lastEmittedProcessed = snapshot.processedBytes
                                lastEmittedAccounted = snapshot.accountedBytes
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: OwnershipNormalizationException) {
                            handleBatchOwnershipNormalizationError(e, item, destinationRoot)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OwnershipNormalizationException) {
            throw e
        } catch (e: MoveBatchDestinationAlreadyExistsException) {
            handleBatchMoveError(e, item, canRetry = false)
        } catch (e: Exception) {
            handleBatchMoveError(e, item)
        } finally {
            // The batch wrote on its client, past destOps, and may have committed files before failing
            if (batchStarted) (destOps as? RoutedLocalFileSystemOps)?.reportWrittenTree(destinationRoot)
        }
    }

    private suspend fun ensureBatchDestinationParent(destinationRoot: LocalPath) {
        val parent = destinationRoot.parent ?: return
        @Suppress("UNCHECKED_CAST")
        (destOps as FileSystemOps<LocalPath, *>).createDir(parent, createParents = true)
    }

    private suspend fun ensureBatchDestinationAbsent(destinationRoot: LocalPath) {
        @Suppress("UNCHECKED_CAST")
        val localDestOps = destOps as FileSystemOps<LocalPath, *>
        val destinationExists = localDestOps.lookup(
            destinationRoot,
            LookupOptions.BASE.copy(fallbackToUnknown = true)
        ).fileType != FileType.UNKNOWN
        if (destinationExists) throw MoveBatchDestinationAlreadyExistsException(destinationRoot)
    }

    private suspend fun normalizeOwnershipIfNeeded(
        fixup: OwnershipFixup,
        destinationRoot: LocalPath,
        route: Route,
    ) {
        when (fixup) {
            OwnershipFixup.None -> Unit
            is OwnershipFixup.InheritNearestExistingDestinationOwner -> {
                ownershipNormalizer.normalizeRecursively(
                    root = destinationRoot,
                    owner = fixup.owner,
                    ops = route.ops,
                )
            }
        }
    }

    private suspend fun cleanupSourceDirectories() {
        log(TAG, DEBUG) { "Cleaning up ${sourceDirectories.size} source directories" }
        val cleanupFailures = mutableListOf<Pair<SPL, Exception>>()

        // Delete in post-order (children deleted before parents)
        while (sourceDirectories.isNotEmpty()) {
            val dir = sourceDirectories.removeFirst()
            val dirLookup = sourceDirectoryLookups[dir] ?: continue

            // Skip if directory was skipped during move
            if (dir in skippedSourceDirs) {
                log(TAG, VERBOSE) { "Skipping cleanup of skipped directory: $dir" }
                continue
            }

            try {
                // Check if directory still exists and is empty
                val currentLookup = sourceOps.lookup(dir, LookupOptions(fallbackToUnknown = true))
                if (currentLookup.fileType == FileType.UNKNOWN) {
                    log(TAG, VERBOSE) { "Directory already deleted: $dir" }
                    continue
                }

                // Check if empty (should be, since we moved all children)
                val children = sourceOps.listFiles(dir)
                if (children.isNotEmpty()) {
                    val error = IllegalStateException("Source directory is not empty after move: $dir (${children.size} children)")
                    log(TAG, WARN) { error.message!! }
                    cleanupFailures.add(dirLookup to error)
                    continue
                }

                // Delete empty directory
                sourceOps.delete(dir)
                log(TAG, VERBOSE) { "Deleted source directory: $dir" }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(TAG, ERROR) { "Failed to cleanup source directory $dir: $e" }
                cleanupFailures.add(dirLookup to e)
            }
        }

        cleanupFailures.forEach { (lookup, error) ->
            handleCleanupSourceDirectoryError(error, lookup)
        }
    }

    private suspend fun handleFileConflict(
        item: WorkItem.MoveFile<SP, SPL, DP>,
        adjustedDest: DP,
        destLookup: DPL
    ) {
        conflictResolver.handleFileConflict(
            sourceLookup = item.sourceLookup,
            destination = adjustedDest,
            destLookup = destLookup,
            onSkip = { skipped.add(it) },
            onRename = { renamedDest ->
                val renamedItem = WorkItem.MoveFile(
                    sourceLookup = item.sourceLookup,
                    destination = renamedDest,
                    topLevelSource = item.topLevelSource
                )
                workQueue.addFirst(renamedItem)
            },
            onOverwrite = { workQueue.addFirst(item.copy(stagedOverwrite = true)) },
            onResolveConflict = {
                workQueue.addFirst(
                    WorkItem.ResolveConflict(
                        item.sourceLookup,
                        adjustedDest,
                        destLookup,
                        item
                    )
                )
            },
            onIssue = onIssue
        )
    }

    private suspend fun handleDirectoryConflict(
        item: WorkItem.CreateDirectory<SP, SPL, DP>,
        adjustedDest: DP,
        destLookup: DPL
    ) {
        conflictResolver.handleDirectoryConflict(
            sourceLookup = item.sourceLookup,
            destination = adjustedDest,
            destLookup = destLookup,
            onSkip = { sourceLookup, markAsSkippedDir ->
                skipped.add(sourceLookup)
                if (markAsSkippedDir) skippedSourceDirs.add(sourceLookup.lookedUp)
            },
            onRename = { renamedDest ->
                renamedSourceDirs[item.sourceLookup.lookedUp] = renamedDest
                val updatedItem = WorkItem.CreateDirectory(
                    sourceLookup = item.sourceLookup,
                    destination = renamedDest,
                    topLevelSource = item.topLevelSource
                )
                workQueue.addFirst(updatedItem)
            },
            onMerge = { moved.add(item.sourceLookup to destLookup) },
            onOverwrite = { recursive -> workQueue.addFirst(item) },
            onResolveConflict = {
                workQueue.addFirst(
                    WorkItem.ResolveConflict(
                        item.sourceLookup,
                        adjustedDest,
                        destLookup,
                        item
                    )
                )
            },
            onIssue = onIssue
        )
    }

    private suspend fun processResolveConflict(
        item: WorkItem.ResolveConflict<SP, SPL, DP, DPL>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        val canMerge = item.originalItem is WorkItem.CreateDirectory<*, *, *> &&
            item.destLookup.fileType == FileType.DIRECTORY

        conflictResolver.processResolveConflict(
            sourceLookup = item.sourceLookup,
            destination = item.destination,
            destLookup = item.destLookup,
            canMerge = canMerge,
            stagedByCaller = item.originalItem is WorkItem.MoveFile<*, *, *> &&
                item.destLookup.fileType != FileType.DIRECTORY,
            onSkip = { sourceLookup, markAsSkippedDir ->
                skipped.add(sourceLookup)
                if (markAsSkippedDir) skippedSourceDirs.add(sourceLookup.lookedUp)
            },
            onOverwrite = { recursive ->
                when (val originalItem = item.originalItem) {
                    is WorkItem.MoveFile<*, *, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val moveItem = originalItem as WorkItem.MoveFile<SP, SPL, DP>
                        workQueue.addFirst(moveItem.copy(stagedOverwrite = true))
                    }

                    else -> workQueue.addFirst(originalItem)
                }
            },
            onMerge = { moved.add(item.sourceLookup to item.destLookup) },
            onRenameSource = { renamedDest ->
                when (val originalItem = item.originalItem) {
                    is WorkItem.MoveFile<*, *, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val moveItem = originalItem as WorkItem.MoveFile<SP, SPL, DP>
                        val updatedItem = WorkItem.MoveFile(
                            sourceLookup = moveItem.sourceLookup,
                            destination = renamedDest,
                            topLevelSource = moveItem.topLevelSource
                        )
                        workQueue.addFirst(updatedItem)
                    }

                    is WorkItem.CreateDirectory<*, *, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        val dirItem = originalItem as WorkItem.CreateDirectory<SP, SPL, DP>
                        val updatedItem = WorkItem.CreateDirectory(
                            sourceLookup = dirItem.sourceLookup,
                            destination = renamedDest,
                            topLevelSource = dirItem.topLevelSource
                        )
                        renamedSourceDirs[dirItem.sourceLookup.lookedUp] = renamedDest
                        workQueue.addFirst(updatedItem)
                    }

                    else -> {
                        log(TAG, ERROR) { "Unexpected original item type: $originalItem" }
                    }
                }
            },
            onRenameDestination = { workQueue.addFirst(item.originalItem) }
        )

        reportItemProgress(item.sourceLookup, item.destination, emit)
    }

    private fun calculateDestinationPath(source: SP, topLevelSource: SP): DP {
        return pathCalculator.calculateDestinationPath(
            source = source,
            topLevelSource = topLevelSource,
            destination = destination,
            sources = sources,
            destinationExistedAsDirectory = destinationExistedAsDirectory
        )
    }

    private fun adjustDestinationForRenames(dest: DP, source: SP): DP {
        return pathCalculator.adjustDestinationForRenames(
            dest = dest,
            source = source,
            renamedSourceDirs = renamedSourceDirs
        )
    }

    private fun isDescendantOfSkippedDir(path: SP): Boolean {
        return pathCalculator.isDescendantOfSkippedDir(
            path = path,
            skippedSourceDirs = skippedSourceDirs
        )
    }

    private suspend fun handleScanError(error: Exception, lookup: SPL, originalItem: WorkItem.ScanSource<SP>) {
        errorHandler.handleScanError(
            error = error,
            lookup = lookup,
            issueResolver = issueResolver,
            onSkip = {
                skipped.add(it)
                skippedSourceDirs.add(it.lookedUp)
                if (originalItem.source in registeredScans) progressTracker.skipItem(it.size ?: 0L)
            },
            onRetry = { workQueue.addFirst(originalItem) },
            onIssue = onIssue,
            tag = TAG
        )
    }

    /**
     * @param canRetry false once the source is provably gone: a retry transfers from the source
     * again, and a move deletes it as part of a successful transfer.
     */
    private suspend fun handleMoveError(
        error: Exception,
        originalItem: WorkItem.MoveFile<SP, SPL, DP>,
        canRetry: Boolean,
    ) {
        errorHandler.handleError(
            error = error,
            sourceLookup = originalItem.sourceLookup,
            destinationPath = originalItem.destination,
            issueResolver = issueResolver,
            progressTracker = progressTracker,
            onSkip = { skipped.add(it) },
            onRetry = if (canRetry) {
                {
                    progressTracker.restartFile()
                    workQueue.addFirst(originalItem)
                }
            } else {
                null
            },
            canRetry = canRetry,
            onIssue = onIssue,
            tag = TAG
        )
    }

    private suspend fun handleDirectoryError(error: Exception, originalItem: WorkItem.CreateDirectory<SP, SPL, DP>) {
        errorHandler.handleError(
            error = error,
            sourceLookup = originalItem.sourceLookup,
            destinationPath = originalItem.destination,
            issueResolver = issueResolver,
            progressTracker = progressTracker,
            onSkip = {
                skipped.add(it)
                skippedSourceDirs.add(it.lookedUp)
            },
            onRetry = { workQueue.addFirst(originalItem) },
            canRetry = true,
            onIssue = onIssue,
            tag = TAG
        )
    }

    private suspend fun handleCleanupSourceDirectoryError(error: Exception, lookup: SPL) {
        log(TAG, ERROR) { "Source directory cleanup failed: ${lookup.lookedUp} - $error" }
        if (issueResolver.skipAllUnknown) return
        if (onIssue == null) throw error

        val issue = PathActionIssue.UnknownError(
            source = lookup,
            destinationPath = lookup.lookedUp,
            exception = error,
            canRetry = false,
            canSkip = true,
        )
        issueResolver.resolveIssue(issue)
    }

    private suspend fun handleBatchOwnershipNormalizationError(
        error: OwnershipNormalizationException,
        originalItem: WorkItem.BatchMoveSubtree<SP, SPL, DP>,
        destinationRoot: LocalPath,
    ) {
        errorHandler.handleError(
            error = error,
            sourceLookup = originalItem.sourceLookup,
            destinationPath = destinationRoot,
            issueResolver = issueResolver,
            progressTracker = progressTracker,
            onSkip = {},
            onRetry = null,
            canRetry = false,
            onIssue = onIssue,
            tag = TAG
        )
    }

    private suspend fun handleBatchMoveError(
        error: Exception,
        originalItem: WorkItem.BatchMoveSubtree<SP, SPL, DP>,
        canRetry: Boolean = true,
    ) {
        errorHandler.handleError(
            error = error,
            sourceLookup = originalItem.sourceLookup,
            destinationPath = originalItem.destination,
            issueResolver = issueResolver,
            progressTracker = progressTracker,
            onSkip = {
                skipped.add(it)
                skippedSourceDirs.add(it.lookedUp)
            },
            onRetry = if (canRetry) {
                { workQueue.addFirst(originalItem) }
            } else {
                null
            },
            canRetry = canRetry,
            onIssue = onIssue,
            tag = TAG
        )
    }

    private suspend fun reportScanProgress(lookup: SPL, emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit) {
        val snapshot = progressTracker.createSnapshot()

        emit(
            MoveAction.State.Active(
                currentSource = lookup,
                currentDestination = null,
                primaryProgress = eu.darken.butler.common.progress.Progress.Data(
                    primary = R.string.general_scan_progress_title.toCaString(),
                    secondary = lookup.userReadablePath,
                    count = eu.darken.butler.common.progress.Progress.Count.Counter(
                        max = snapshot.totalItems
                    )
                ),
                totalBytes = snapshot.totalBytes,
            )
        )
    }

    /**
     * Throttled progress report for a completion that moved no bytes.
     */
    private suspend fun reportItemProgress(
        lookup: SPL,
        destination: DP,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        if (progressTracker.shouldReportProgress()) reportProgress(lookup, destination, emit)
    }

    private suspend fun reportProgress(
        lookup: SPL,
        destination: DP,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        val snapshot = progressTracker.createSnapshot()
        lastEmittedItems = snapshot.itemsProcessed
        lastEmittedProcessed = snapshot.processedBytes
        lastEmittedAccounted = snapshot.accountedBytes

        emit(
            MoveAction.State.Active(
                currentSource = lookup,
                currentDestination = destination,
                primaryProgress = eu.darken.butler.common.progress.Progress.Data(
                    primary = R.string.general_move_progress_title.toCaString(),
                    secondary = lookup.userReadablePath,
                    count = eu.darken.butler.common.progress.Progress.Count.Counter(
                        current = snapshot.itemsProcessed,
                        max = snapshot.totalItems
                    ),
                    extra = progressTracker.performanceHistory
                ),
                secondaryProgress = eu.darken.butler.common.progress.Progress.Data(
                    primary = lookup.lookedUp.name.toCaString(),
                    secondary = eu.darken.butler.common.ca.CaString.EMPTY,
                    count = eu.darken.butler.common.progress.Progress.Count.Size(
                        current = snapshot.currentFileBytes,
                        max = snapshot.currentFileSize
                    )
                ),
                movedBytes = snapshot.processedBytes,
                totalBytes = snapshot.totalBytes,
                currentFileSize = snapshot.currentFileSize,
                currentFileBytes = snapshot.currentFileBytes,
                currentFileStartTime = snapshot.currentFileStartTime
            )
        )
    }

    private suspend fun emitBatchProgress(
        state: MoveAction.State.Active<LocalPath, *, LocalPath, *>,
        emit: suspend (MoveAction.State<SP, SPL, DP, DPL>) -> Unit
    ) {
        @Suppress("UNCHECKED_CAST")
        emit(
            MoveAction.State.Active(
                currentSource = state.currentSource as SPL,
                currentDestination = state.currentDestination as DP?,
                primaryProgress = state.primaryProgress,
                secondaryProgress = state.secondaryProgress,
                movedBytes = totalBytesTransferred + state.movedBytes,
                totalBytes = progressTracker.totalBytes + state.totalBytes,
                currentFileSize = state.currentFileSize,
                currentFileBytes = state.currentFileBytes,
                currentFileStartTime = state.currentFileStartTime,
            )
        )
    }

    private fun moveActionOptions(): MoveAction.Options = MoveAction.Options(
        preserveAttributes = options.preserveAttributes,
        overwrite = options.overwrite,
        attemptAtomicMove = options.attemptAtomicMove,
    )

    companion object {
        private val TAG = logTag("PathOperation", "GenericMove")
        private const val CASE_RENAME_NAME_ATTEMPTS = 8
        private val CASE_RENAME_ALIAS_RETRY_START = 10.milliseconds
        private val CASE_RENAME_ALIAS_RETRY_MAX = 320.milliseconds
    }
}

private class MoveBatchDestinationAlreadyExistsException(path: LocalPath) :
    IllegalStateException("Batch destination already exists; refusing exact subtree retry: $path")

/**
 * Extension function for easy use of GenericPathMove.
 *
 * Supports both same-type and cross-type operations:
 * - **Same-type** (SP=DP): Pass same FileSystemOps instance for both parameters
 * - **Cross-type** (SP≠DP): Pass different FileSystemOps instances
 */
fun <
    SP : APath<SP>, SPL : APathLookup<SP>,  // Source types
    DP : APath<DP>, DPL : APathLookup<DP>   // Destination types
    > Collection<SP>.moveGeneric(
    destination: DP,
    sourceOps: FileSystemOps<SP, SPL>,
    destOps: FileSystemOps<DP, DPL>,
    strategy: TransferStrategy<SP, SPL, DP, DPL>,
    options: TransferStrategy.Options = TransferStrategy.Options(),
    progressClock: Clock = Clock.System,
    onIssue: (suspend (PathActionIssue) -> PathActionIssue.Resolution)? = null,
): Flow<MoveAction.State<SP, SPL, DP, DPL>> = GenericPathMove(
    sources = this,
    destination = destination,
    sourceOps = sourceOps,
    destOps = destOps,
    strategy = strategy,
    options = options,
    onIssue = onIssue,
    progressClock = progressClock,
).execute()
