package eu.darken.butler.common.files.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.darken.butler.common.adb.AdbManager
import eu.darken.butler.common.files.APathGateway
import eu.darken.butler.common.files.FileSystemOps
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.LookupOptions
import eu.darken.butler.common.files.actions.CreateAction
import eu.darken.butler.common.files.actions.DeleteAction
import eu.darken.butler.common.files.errors.PathPermissionDeniedException
import eu.darken.butler.common.files.local.accessibility.LocalPathAccessChecker
import eu.darken.butler.common.files.local.ipc.FileOpsClient
import eu.darken.butler.common.files.local.routing.AccessMode
import eu.darken.butler.common.files.local.routing.LocalPathRoutingPolicy
import eu.darken.butler.common.files.local.routing.ModeSession
import eu.darken.butler.common.files.local.routing.ModeSessionFactory
import eu.darken.butler.common.files.local.routing.RouteDecision
import eu.darken.butler.common.files.local.service.IsolatedServiceClient
import eu.darken.butler.common.files.mediastore.MediaIndexer
import eu.darken.butler.common.files.mediastore.MediaIndexer.WrittenAs
import eu.darken.butler.common.files.metadata.FileType
import eu.darken.butler.common.root.RootManager
import eu.darken.butler.common.root.service.RootServiceClient
import eu.darken.butler.common.sharedresource.KeepAlive
import eu.darken.butler.common.sharedresource.Resource
import eu.darken.butler.common.storage.StorageManager2
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import okio.FileHandle
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.EmptyApp
import testhelpers.coroutine.TestDispatcherProvider
import testhelpers.coroutine.runTest2
import java.io.IOException
import kotlin.time.Instant

/**
 * Tests for resource lifetimes and escalation error priority in LocalGateway.
 *
 * Locks down the semantics of the mode-dispatch refactoring:
 * - IPC service resources for walk()/file() are released on completion, cancellation,
 *   and mid-acquisition failure (leak fix).
 * - Explicit walk(ROOT/ADB) does not pre-check root/ADB availability (historic behavior).
 * - AUTO escalation never converts an original error into NO_MECHANISM when no
 *   escalation mechanism is available.
 * - walk(AUTO) runs through RoutedLocalWalker: collection-time IO failures escalate
 *   mid-walk through untried modes, and all mode sessions are closed when the flow ends.
 * - Routed AUTO operations close their mode sessions even when collection fails.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29], application = EmptyApp::class)
class LocalGatewayResourceLifetimeTest : BaseTest() {

    private lateinit var mockFileSystemOps: LocalFileSystemOps
    private lateinit var mockRootManager: RootManager
    private lateinit var mockAdbManager: AdbManager
    private lateinit var mockAccessChecker: LocalPathAccessChecker
    private lateinit var mockIsolatedServiceClient: IsolatedServiceClient
    private lateinit var mockStorageManager: StorageManager2
    private lateinit var mockRoutingPolicy: LocalPathRoutingPolicy
    private lateinit var mockModeSessionFactory: ModeSessionFactory
    private lateinit var mockRootServiceClient: RootServiceClient
    private lateinit var mockFileOpsClient: FileOpsClient
    private lateinit var dispatcherProvider: TestDispatcherProvider
    private lateinit var testScope: TestScope
    private lateinit var gateway: LocalGateway
    private lateinit var mockMediaIndexer: MediaIndexer

    @Before
    fun setup() {
        mockFileSystemOps = mockk()
        mockRootManager = mockk()
        mockAdbManager = mockk()
        mockAccessChecker = mockk(relaxed = true)
        mockIsolatedServiceClient = mockk(relaxed = true)
        mockStorageManager = mockk(relaxed = true)
        mockRoutingPolicy = mockk(relaxed = true)
        mockModeSessionFactory = mockk(relaxed = true)
        mockRootServiceClient = mockk(relaxed = true)
        mockFileOpsClient = mockk()
        dispatcherProvider = TestDispatcherProvider()
        testScope = TestScope()
        mockMediaIndexer = mockk(relaxed = true)

        every { mockRootManager.useRoot } returns flowOf(false)
        every { mockAdbManager.useAdb } returns flowOf(false)
        every { mockRootManager.serviceClient } returns mockRootServiceClient
        every { mockAdbManager.serviceClient } returns mockk(relaxed = true)
        every { mockAccessChecker.shouldTryNormalAccess(any(), any()) } returns true

        gateway = LocalGateway(
            appScope = testScope,
            dispatcherProvider = dispatcherProvider,
            fileSystemOps = mockFileSystemOps,
            rootManager = mockRootManager,
            adbManager = mockAdbManager,
            accessChecker = mockAccessChecker,
            isolatedServiceClient = mockIsolatedServiceClient,
            storageManager = mockStorageManager,
            routingPolicy = mockRoutingPolicy,
            modeSessionFactory = mockModeSessionFactory,
            mediaIndexer = mockMediaIndexer,
        )
    }

    private fun mockRootResource(): Resource<RootServiceClient.Connection> {
        val connection = mockk<RootServiceClient.Connection> {
            every { clientModules } returns listOf(mockFileOpsClient)
        }
        return mockk<Resource<RootServiceClient.Connection>> {
            every { item } returns connection
            every { close() } just Runs
        }
    }

    private fun lookup(path: LocalPath, type: FileType = FileType.FILE): LocalPathLookup = LocalPathLookup(
        lookedUp = path,
        fileType = type,
        size = 0L,
        modifiedAt = Instant.fromEpochMilliseconds(0),
    )

    // ========================================================================
    // walk() — IPC resource lifetime
    // ========================================================================

    // walkViaIpc acquires the held resource first, runModuleAction's session resource second

    @Test
    fun `walk ROOT direct closes held resource only after flow completes`() = runTest2 {
        val path = LocalPath.build("/data/dir")
        val heldResource = mockRootResource()
        val sessionResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(heldResource, sessionResource)
        coEvery { mockFileOpsClient.walk(path, any(), any(), any()) } returns flowOf(lookup(path.child("file")))

        // Note: useRoot is false — explicit walk(ROOT) intentionally skips the availability pre-check
        val walkFlow = gateway.walk(
            path = path,
            lookupOptions = LookupOptions.BASE,
            walkOptions = APathGateway.WalkOptions(),
            mode = LocalGateway.Mode.ROOT,
        )

        // Held resource must survive flow construction
        verify(exactly = 0) { heldResource.close() }

        walkFlow.toList().size shouldBe 1

        verify(exactly = 1) { heldResource.close() }
    }

    @Test
    fun `walk ROOT direct closes held resource when flow is cancelled`() = runTest2 {
        val path = LocalPath.build("/data/dir")
        val heldResource = mockRootResource()
        val sessionResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(heldResource, sessionResource)
        coEvery { mockFileOpsClient.walk(path, any(), any(), any()) } returns flow {
            while (true) emit(lookup(path.child("file")))
        }

        gateway.walk(
            path = path,
            lookupOptions = LookupOptions.BASE,
            walkOptions = APathGateway.WalkOptions(),
            mode = LocalGateway.Mode.ROOT,
        ).first()

        verify(exactly = 1) { heldResource.close() }
    }

    @Test
    fun `walk ROOT direct closes held resource if IPC walk setup fails`() = runTest2 {
        val path = LocalPath.build("/data/dir")
        val heldResource = mockRootResource()
        val sessionResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(heldResource, sessionResource)
        coEvery { mockFileOpsClient.walk(path, any(), any(), any()) } throws IOException("boom")

        shouldThrow<IOException> {
            gateway.walk(
                path = path,
                lookupOptions = LookupOptions.BASE,
                walkOptions = APathGateway.WalkOptions(),
                mode = LocalGateway.Mode.ROOT,
            )
        }

        verify(exactly = 1) { heldResource.close() }
    }

    @Test
    fun `walk AUTO escalates after collection-time IOException and closes mode sessions`() = runTest2 {
        val path = LocalPath.build("/sdcard/dir")
        every { mockRootManager.useRoot } returns flowOf(true)

        val directLease = RecordingKeepAlive()
        val rootLease = RecordingKeepAlive()
        val directOps = mockk<FileSystemOps<LocalPath, LocalPathLookup>>()
        val rootOps = mockk<FileSystemOps<LocalPath, LocalPathLookup>>()
        coEvery { directOps.lookup(path, any()) } returns lookup(path, FileType.DIRECTORY)
        coEvery { directOps.lookupFiles(path, any()) } throws IOException("boom")
        coEvery { rootOps.lookupFiles(path, any()) } returns listOf(lookup(path.child("file")))

        coEvery { mockRoutingPolicy.classify(any(), any(), any()) } returns RouteDecision.Allowed(AccessMode.DIRECT)
        coEvery { mockModeSessionFactory.open(AccessMode.DIRECT) } returns ModeSession(
            mode = AccessMode.DIRECT,
            ops = directOps,
            batch = null,
            lease = directLease,
        )
        coEvery { mockModeSessionFactory.open(AccessMode.ROOT) } returns ModeSession(
            mode = AccessMode.ROOT,
            ops = rootOps,
            batch = null,
            lease = rootLease,
        )

        val walkFlow = gateway.walk(
            path = path,
            lookupOptions = LookupOptions.BASE,
            walkOptions = APathGateway.WalkOptions(),
            mode = LocalGateway.Mode.AUTO,
        )

        // Sessions open lazily during collection, never at flow construction
        coVerify(exactly = 0) { mockModeSessionFactory.open(any()) }

        walkFlow.toList().map { it.lookedUp } shouldBe listOf(path.child("file"))

        // The collection-time IO failure escalated to ROOT instead of surfacing
        coVerify(exactly = 1) { mockModeSessionFactory.open(AccessMode.ROOT) }
        // The routed walker closes its session registry when the flow completes
        directLease.isClosed shouldBe true
        rootLease.isClosed shouldBe true
    }

    @Test
    fun `walk AUTO closes mode sessions when the flow is cancelled`() = runTest2 {
        val path = LocalPath.build("/sdcard/dir")

        val directLease = RecordingKeepAlive()
        val directOps = mockk<FileSystemOps<LocalPath, LocalPathLookup>>()
        coEvery { directOps.lookup(path, any()) } returns lookup(path, FileType.DIRECTORY)
        coEvery { directOps.lookupFiles(path, any()) } returns listOf(
            lookup(path.child("file1")),
            lookup(path.child("file2")),
        )

        coEvery { mockRoutingPolicy.classify(any(), any(), any()) } returns RouteDecision.Allowed(AccessMode.DIRECT)
        coEvery { mockModeSessionFactory.open(AccessMode.DIRECT) } returns ModeSession(
            mode = AccessMode.DIRECT,
            ops = directOps,
            batch = null,
            lease = directLease,
        )

        gateway.walk(
            path = path,
            lookupOptions = LookupOptions.BASE,
            walkOptions = APathGateway.WalkOptions(),
            mode = LocalGateway.Mode.AUTO,
        ).first()

        directLease.isClosed shouldBe true
    }

    // ========================================================================
    // file() — IPC resource lifetime
    // ========================================================================

    // fileViaIpc get() order: keepResourcesAlive (1st), runModuleAction session (2nd), held resource (3rd)

    @Test
    fun `file ROOT closes held resource only when FileHandle is closed`() = runTest2 {
        val path = LocalPath.build("/data/file")
        every { mockRootManager.useRoot } returns flowOf(true)
        val keepAliveResource = mockRootResource()
        val sessionResource = mockRootResource()
        val heldResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(keepAliveResource, sessionResource, heldResource)
        coEvery { mockFileOpsClient.file(path, true) } returns mockk<FileHandle>(relaxed = true)

        val handle = gateway.file(path, readWrite = true, mode = LocalGateway.Mode.ROOT)

        // Held resource must survive until the caller closes the handle
        verify(exactly = 0) { heldResource.close() }

        handle.close()

        verify(exactly = 1) { heldResource.close() }
    }

    @Test
    fun `file ROOT closes held resource if file open fails after acquisition`() = runTest2 {
        val path = LocalPath.build("/data/file")
        every { mockRootManager.useRoot } returns flowOf(true)
        val keepAliveResource = mockRootResource()
        val sessionResource = mockRootResource()
        val heldResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(keepAliveResource, sessionResource, heldResource)
        coEvery { mockFileOpsClient.file(path, true) } throws IOException("boom")

        shouldThrow<IOException> {
            gateway.file(path, readWrite = true, mode = LocalGateway.Mode.ROOT)
        }

        verify(exactly = 1) { heldResource.close() }
    }

    @Test
    fun `file ROOT read-write handle reports the write after releasing the held resource`() = runTest2 {
        val path = LocalPath.build("/data/file")
        every { mockRootManager.useRoot } returns flowOf(true)
        val heldResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(mockRootResource(), mockRootResource(), heldResource)
        coEvery { mockFileOpsClient.file(path, true) } returns mockk<FileHandle>(relaxed = true)

        val handle = gateway.file(path, readWrite = true, mode = LocalGateway.Mode.ROOT)
        verify(exactly = 0) { mockMediaIndexer.notifyWritten(any(), any()) }

        handle.close()

        verifyOrder {
            heldResource.close()
            mockMediaIndexer.notifyWritten(path, WrittenAs.FILE)
        }
    }

    @Test
    fun `file ROOT handle whose close fails still releases the held resource and reports nothing`() = runTest2 {
        val path = LocalPath.build("/data/file")
        every { mockRootManager.useRoot } returns flowOf(true)
        val heldResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(mockRootResource(), mockRootResource(), heldResource)
        coEvery { mockFileOpsClient.file(path, true) } returns object : FileHandle(readWrite = true) {
            override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = -1
            override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = Unit
            override fun protectedFlush() = Unit
            override fun protectedResize(size: Long) = Unit
            override fun protectedSize() = 0L
            override fun protectedClose() = throw IOException("connection lost")
        }

        val handle = gateway.file(path, readWrite = true, mode = LocalGateway.Mode.ROOT)

        shouldThrow<IOException> { handle.close() }
        verify(exactly = 1) { heldResource.close() }
        verify(exactly = 0) { mockMediaIndexer.notifyWritten(any(), any()) }
    }

    @Test
    fun `file ROOT read-only handle is not wrapped for reporting`() = runTest2 {
        val path = LocalPath.build("/data/file")
        every { mockRootManager.useRoot } returns flowOf(true)
        val heldResource = mockRootResource()
        coEvery { mockRootServiceClient.get() } returnsMany listOf(mockRootResource(), mockRootResource(), heldResource)
        coEvery { mockFileOpsClient.file(path, false) } returns mockk<FileHandle>(relaxed = true)

        gateway.file(path, readWrite = false, mode = LocalGateway.Mode.ROOT).close()

        verify(exactly = 1) { heldResource.close() }
        verify(exactly = 0) { mockMediaIndexer.notifyWritten(any(), any()) }
    }

    // ========================================================================
    // create() — escalation error priority
    // ========================================================================

    @Test
    fun `create AUTO surfaces original error when escalation is unavailable`() = runTest2 {
        val target = LocalPath.build("/sdcard/newfile")
        // Target doesn't exist yet
        coEvery { mockFileSystemOps.lookup(target, any()) } returns lookup(target, FileType.UNKNOWN)
        coEvery { mockFileSystemOps.createFile(target) } throws SecurityException("Permission denied")

        val thrown = shouldThrow<PathPermissionDeniedException> {
            gateway.create(
                target = target,
                type = CreateAction.CreateType.FILE,
                options = CreateAction.Options(),
                mode = LocalGateway.Mode.AUTO,
            ).collect()
        }

        // The original permission error must surface, never NO_MECHANISM
        thrown.reason shouldBe PathPermissionDeniedException.Reason.ACCESS_DENIED
        (thrown.cause is SecurityException) shouldBe true
    }

    // ========================================================================
    // delete() AUTO — routed mode session lifetime
    // ========================================================================

    @Test
    fun `delete AUTO closes mode sessions when collection fails`() = runTest2 {
        val target = LocalPath.build("/sdcard/doomed")
        val lease = RecordingKeepAlive()
        val sessionOps = mockk<FileSystemOps<LocalPath, LocalPathLookup>>(relaxed = true)
        coEvery { sessionOps.lookup(any(), any()) } throws IOException("boom")
        coEvery { mockRoutingPolicy.classify(any(), any(), any()) } returns RouteDecision.Allowed(AccessMode.DIRECT)
        coEvery { mockModeSessionFactory.open(AccessMode.DIRECT) } returns ModeSession(
            mode = AccessMode.DIRECT,
            ops = sessionOps,
            batch = null,
            lease = lease,
        )

        shouldThrow<Exception> {
            gateway.delete(
                targets = setOf(target),
                options = DeleteAction.Options(),
                mode = LocalGateway.Mode.AUTO,
            ).collect()
        }

        lease.isClosed shouldBe true
    }

    @Test
    fun `delete AUTO closes mode sessions after successful completion`() = runTest2 {
        val target = LocalPath.build("/sdcard/doomed")
        val lease = RecordingKeepAlive()
        val sessionOps = mockk<FileSystemOps<LocalPath, LocalPathLookup>>(relaxed = true)
        coEvery { sessionOps.lookup(any(), any()) } answers { lookup(firstArg()) }
        coEvery { mockRoutingPolicy.classify(any(), any(), any()) } returns RouteDecision.Allowed(AccessMode.DIRECT)
        coEvery { mockModeSessionFactory.open(AccessMode.DIRECT) } returns ModeSession(
            mode = AccessMode.DIRECT,
            ops = sessionOps,
            batch = null,
            lease = lease,
        )

        gateway.delete(
            targets = setOf(target),
            options = DeleteAction.Options(),
            mode = LocalGateway.Mode.AUTO,
        ).collect()

        lease.isClosed shouldBe true
    }

    private class RecordingKeepAlive : KeepAlive {
        override val resourceId: String = "test"
        override var isClosed: Boolean = false
            private set

        override fun close() {
            isClosed = true
        }
    }
}
