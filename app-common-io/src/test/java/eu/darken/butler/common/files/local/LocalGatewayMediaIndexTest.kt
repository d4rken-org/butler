package eu.darken.butler.common.files.local

import eu.darken.butler.common.adb.AdbManager
import eu.darken.butler.common.files.APath
import eu.darken.butler.common.files.APathLookup
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.MoveOutcome
import eu.darken.butler.common.files.actions.CopyAction
import eu.darken.butler.common.files.actions.CreateAction
import eu.darken.butler.common.files.actions.MoveAction
import eu.darken.butler.common.files.local.accessibility.LocalPathAccessChecker
import eu.darken.butler.common.files.local.routing.AccessMode
import eu.darken.butler.common.files.local.routing.BatchEligibility
import eu.darken.butler.common.files.local.routing.LocalPathRoutingPolicy
import eu.darken.butler.common.files.local.routing.ModeSession
import eu.darken.butler.common.files.local.routing.ModeSessionFactory
import eu.darken.butler.common.files.local.routing.RouteDecision
import eu.darken.butler.common.files.mediastore.MediaIndexer
import eu.darken.butler.common.files.mediastore.MediaIndexer.WrittenAs
import eu.darken.butler.common.files.metadata.FileType
import eu.darken.butler.common.root.RootManager
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.buffer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream

class LocalGatewayMediaIndexTest : BaseTest() {

    @TempDir
    lateinit var tempDir: File

    private val indexer: MediaIndexer = mockk(relaxed = true)
    private val realOps = LocalFileSystemOps(mockk(relaxed = true))

    private val routingPolicy: LocalPathRoutingPolicy = mockk(relaxed = true) {
        coEvery { classify(any(), any(), any()) } returns RouteDecision.Allowed(AccessMode.DIRECT)
        every { proactiveChildren(any()) } returns emptySet()
        coEvery { batchEligibility(any()) } returns BatchEligibility.Ineligible("test")
    }

    private fun gateway(ops: LocalFileSystemOps = realOps) = LocalGateway(
        appScope = TestScope(),
        dispatcherProvider = TestDispatcherProvider(),
        fileSystemOps = ops,
        rootManager = mockk<RootManager> { every { useRoot } returns flowOf(false) },
        adbManager = mockk<AdbManager> { every { useAdb } returns flowOf(false) },
        accessChecker = mockk<LocalPathAccessChecker> { every { shouldTryNormalAccess(any(), any()) } returns true },
        isolatedServiceClient = mockk(relaxed = true),
        storageManager = mockk(relaxed = true),
        routingPolicy = routingPolicy,
        modeSessionFactory = mockk<ModeSessionFactory> {
            coEvery { open(AccessMode.DIRECT) } answers { ModeSession(AccessMode.DIRECT, ops, null, null) }
        },
        mediaIndexer = indexer,
    )

    private fun path(vararg segments: String) = LocalPath.build(tempDir, *segments)

    private fun file(vararg segments: String, content: String = "data"): LocalPath =
        path(*segments).also { it.file.parentFile!!.mkdirs(); it.file.writeText(content) }

    private fun verifyNoWriteReported() {
        verify(exactly = 0) { indexer.notifyWritten(any<APath<*>>(), any()) }
        verify(exactly = 0) { indexer.notifyWritten(any<Collection<APathLookup<*>>>()) }
    }

    @Test
    fun `an output stream reports its file once, after it closed`() = runTest {
        val target = path("photo.jpg")

        val stream = gateway().openOutputStream(target)
        stream.write("pixels".toByteArray())
        verifyNoWriteReported()

        stream.close()
        stream.close()

        verify(exactly = 1) { indexer.notifyWritten(target, WrittenAs.FILE) }
        target.file.readText() shouldBe "pixels"
    }

    @Test
    fun `an output stream whose close fails reports nothing`() = runTest {
        val target = path("photo.jpg")
        val ops = mockk<LocalFileSystemOps> {
            coEvery { openOutputStream(target, false) } returns object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun close() = throw IOException("disk full")
            }
        }

        val stream = gateway(ops).openOutputStream(target)
        shouldThrow<IOException> { stream.close() }

        verifyNoWriteReported()
    }

    @Test
    fun `an output stream that cannot be opened reports nothing`() = runTest {
        val target = path("photo.jpg")
        val ops = mockk<LocalFileSystemOps> {
            coEvery { openOutputStream(target, false) } throws IOException("read-only")
        }

        shouldThrow<IOException> { gateway(ops).openOutputStream(target) }

        verifyNoWriteReported()
    }

    @Test
    fun `a read-write handle reports its file after it closed, a read-only one never`() = runTest {
        val target = file("photo.jpg", content = "old")
        val gateway = gateway()

        gateway.file(target, readWrite = false).use { it.size() shouldBe 3L }
        verifyNoWriteReported()

        val handle = gateway.file(target, readWrite = true)
        handle.resize(0)
        handle.sink().buffer().use { it.writeUtf8("new") }
        verifyNoWriteReported()

        handle.close()
        verify(exactly = 1) { indexer.notifyWritten(target, WrittenAs.FILE) }
        target.file.readText() shouldBe "new"
    }

    @Test
    fun `createFile reports the new file`() = runTest {
        val target = path("empty.txt")

        gateway().createFile(target)

        verify(exactly = 1) { indexer.notifyWritten(target, WrittenAs.FILE) }
    }

    @Test
    fun `a move reports its destination only when it moved`() = runTest {
        val source = path("a.jpg")
        val moved = path("b.jpg")
        val refused = path("c.jpg")
        val ops = mockk<LocalFileSystemOps> {
            coEvery { move(source, moved) } returns MoveOutcome.Moved
            coEvery { move(source, refused) } returns MoveOutcome.NotSupported("test")
        }
        val gateway = gateway(ops)

        gateway.move(source, refused) shouldBe MoveOutcome.NotSupported("test")
        verifyNoWriteReported()

        gateway.move(source, moved) shouldBe MoveOutcome.Moved
        verify(exactly = 1) { indexer.notifyWritten(moved, WrittenAs.FILE_OR_DIRECTORY) }
    }

    @Test
    fun `a renamed directory is reported for expansion`() = runTest {
        file("Trip", "a.jpg")
        val renamed = path("Holiday")

        gateway().move(path("Trip"), renamed) shouldBe MoveOutcome.Moved

        verify(exactly = 1) { indexer.notifyWritten(renamed, WrittenAs.FILE_OR_DIRECTORY) }
        renamed.child("a.jpg").file.exists() shouldBe true
    }

    @Test
    fun `a routed copy reports each file as it is committed and not the result again`() = runTest {
        file("src", "Trip", "a.jpg")
        file("src", "Trip", "Day 2", "b.jpg")
        val destination = path("dst").also { it.file.mkdirs() }

        val result = gateway().copy(setOf(path("src", "Trip")), destination, null, CopyAction.Options()).last()

        (result as CopyAction.State.Completed).copied.size shouldBe 4
        verify(exactly = 1) { indexer.notifyWritten(path("dst", "Trip", "a.jpg"), WrittenAs.FILE) }
        verify(exactly = 1) { indexer.notifyWritten(path("dst", "Trip", "Day 2", "b.jpg"), WrittenAs.FILE) }
        verify(exactly = 2) { indexer.notifyWritten(any<APath<*>>(), any()) }
        verify(exactly = 0) { indexer.notifyWritten(any<Collection<APathLookup<*>>>()) }
    }

    @Test
    fun `a routed copy cancelled midway has reported the files it committed`() = runTest {
        val sources = (1..3).map { file("src", "$it.jpg") }.toSet()
        val destination = path("dst").also { it.file.mkdirs() }
        val reported = mutableListOf<APath<*>>()
        var copyJob: Job? = null
        every { indexer.notifyWritten(any<APath<*>>(), WrittenAs.FILE) } answers {
            reported.add(firstArg())
            if (reported.size == 2) copyJob!!.cancel()
        }
        val gateway = gateway()

        copyJob = launch { gateway.copy(sources, destination, null, CopyAction.Options()).collect() }
        copyJob.join()

        reported.size shouldBe 2
        reported.forEach { (it as LocalPath).file.exists() shouldBe true }
        destination.file.listFiles()!!.size shouldBe 2
        verify(exactly = 0) { indexer.notifyWritten(any<Collection<APathLookup<*>>>()) }
    }

    @Test
    fun `a routed move reports the renamed files`() = runTest {
        val source = file("a.jpg")
        val destination = path("dst").also { it.file.mkdirs() }

        gateway().move(setOf(source), destination, null, MoveAction.Options()).last()

        verify(exactly = 1) { indexer.notifyWritten(path("dst", "a.jpg"), WrittenAs.FILE_OR_DIRECTORY) }
        verify(exactly = 0) { indexer.notifyWritten(any<Collection<APathLookup<*>>>()) }
    }

    @Test
    fun `an explicit-mode copy reports its result before emitting it`() = runTest {
        file("src", "a.jpg")
        val destination = path("dst").also { it.file.mkdirs() }
        val gateway = gateway()

        val states = gateway.copy(
            setOf(path("src", "a.jpg")),
            destination,
            null,
            CopyAction.Options(),
            LocalGateway.Mode.DIRECT,
        ).toList()

        states.last().shouldBeCompletedWith(path("dst", "a.jpg"))
        verify(exactly = 1) {
            indexer.notifyWritten(match<Collection<APathLookup<*>>> { results ->
                results.map { it.lookedUp } == listOf(path("dst", "a.jpg"))
            })
        }
    }

    @Test
    fun `create reports a new file but not a new directory`() = runTest {
        val gateway = gateway()

        gateway.create(path("new.txt"), CreateAction.CreateType.FILE, CreateAction.Options()).last()
        gateway.create(path("New folder"), CreateAction.CreateType.DIRECTORY, CreateAction.Options()).last()

        verify(exactly = 1) { indexer.notifyWritten(path("new.txt"), WrittenAs.FILE) }
        verify(exactly = 1) { indexer.notifyWritten(any<APath<*>>(), any()) }
    }

    private fun CopyAction.State<*, *, *, *>.shouldBeCompletedWith(vararg destinations: LocalPath) {
        val copied = (this as CopyAction.State.Completed<*, *, *, *>).copied.map { it.second }
        copied.map { it.lookedUp } shouldContainExactlyInAnyOrder destinations.toList()
        copied.forEach { it.fileType shouldBe FileType.FILE }
    }
}
