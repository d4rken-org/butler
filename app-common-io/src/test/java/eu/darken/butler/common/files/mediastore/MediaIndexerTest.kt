package eu.darken.butler.common.files.mediastore

import dagger.Lazy
import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.common.files.APathGateway
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.LookupOptions
import eu.darken.butler.common.files.WebDavPath
import eu.darken.butler.common.files.local.LocalGateway
import eu.darken.butler.common.files.local.LocalPathLookup
import eu.darken.butler.common.files.mediastore.MediaIndexer.WrittenAs
import eu.darken.butler.common.files.metadata.FileType
import eu.darken.butler.common.storage.StorageEnvironment
import eu.darken.butler.common.storage.StorageManager2
import eu.darken.butler.common.storage.StorageVolumeX
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MediaIndexerTest : BaseTest() {

    private class FakeScanner : MediaScanner {
        val batches = mutableListOf<List<String>>()
        var onScan: suspend (List<String>) -> MediaScanner.Result = {
            MediaScanner.Result(requested = it.size, completed = it.size, indexed = it.size)
        }

        override suspend fun scan(paths: List<String>): MediaScanner.Result {
            batches.add(paths)
            return onScan(paths)
        }

        val scanned: List<String>
            get() = batches.flatten()
    }

    private val enabled = MutableStateFlow(true)
    private val scanner = FakeScanner()
    private val gateway: LocalGateway = mockk()

    private val settings: MediaIndexSettings = mockk {
        every { isEnabled } returns mockk<DataStoreValue<Boolean>> { every { flow } returns enabled }
    }

    private val pathFilter = MediaIndexPathFilter(
        storageEnvironment = mockk<StorageEnvironment> {
            every { ourPublicDirs } returns listOf(LocalPath.build("/storage/emulated/0/Android/data/eu.darken.butler"))
            every { ourPrivateDirs } returns listOf(LocalPath.build("/data/user/0/eu.darken.butler"))
        },
        storageManager = mockk<StorageManager2> {
            every { storageVolumes } returns listOf(
                mockk<StorageVolumeX> {
                    every { directory } returns File("/storage/emulated/0")
                    every { isPrimary } returns true
                },
                mockk<StorageVolumeX> {
                    every { directory } returns File("/storage/ABCD-1234")
                    every { isPrimary } returns false
                },
            )
        },
    )

    private fun TestScope.createIndexer() = MediaIndexer(
        appScope = backgroundScope,
        dispatcherProvider = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
        settings = settings,
        scanner = scanner,
        pathFilter = pathFilter,
        localGateway = Lazy { gateway },
    )

    // The worker runs in backgroundScope, which advanceUntilIdle does not wait for
    private fun TestScope.settle() {
        advanceTimeBy(MediaIndexer.MAX_WAIT * 2)
        runCurrent()
    }

    private fun shared(name: String) = LocalPath.build("/storage/emulated/0/DCIM/$name")

    private fun lookup(path: LocalPath, type: FileType) = LocalPathLookup(
        lookedUp = path,
        fileType = type,
        size = 0L,
        modifiedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `a write is scanned once the writes settle`() = runTest {
        val indexer = createIndexer()

        indexer.notifyWritten(shared("a.jpg"), WrittenAs.FILE)
        advanceTimeBy(MediaIndexer.DEBOUNCE - 1.milliseconds)
        scanner.batches shouldBe emptyList()

        advanceTimeBy(2.milliseconds)
        runCurrent()
        scanner.batches shouldContainExactly listOf(listOf("/storage/emulated/0/DCIM/a.jpg"))
    }

    @Test
    fun `a steady stream of writes is scanned after the maximum wait`() = runTest {
        val indexer = createIndexer()

        var written = 0
        while (testScheduler.currentTime < 10_000) {
            indexer.notifyWritten(shared("${written++}.jpg"), WrittenAs.FILE)
            advanceTimeBy(500.milliseconds)
            if (scanner.batches.isNotEmpty()) break
        }

        scanner.batches.size shouldBe 1
        testScheduler.currentTime shouldBe MediaIndexer.MAX_WAIT.inWholeMilliseconds + 500
    }

    @Test
    fun `repeated writes of a path are scanned once`() = runTest {
        val indexer = createIndexer()

        repeat(3) { indexer.notifyWritten(shared("a.jpg"), WrittenAs.FILE) }
        indexer.notifyWritten(LocalPath.build("/sdcard/DCIM/b.jpg"), WrittenAs.FILE)
        indexer.notifyWritten(shared("b.jpg"), WrittenAs.FILE)
        settle()

        scanner.scanned shouldContainExactly listOf(
            "/storage/emulated/0/DCIM/a.jpg",
            "/storage/emulated/0/DCIM/b.jpg",
        )
    }

    @Test
    fun `many writes are scanned in batches of 100`() = runTest {
        val indexer = createIndexer()

        (1..250).forEach { indexer.notifyWritten(shared("$it.jpg"), WrittenAs.FILE) }
        settle()

        scanner.batches.map { it.size } shouldBe listOf(100, 100, 50)
        scanner.scanned.toSet().size shouldBe 250
    }

    @Test
    fun `excluded and non-local paths are never scanned`() = runTest {
        val indexer = createIndexer()

        indexer.notifyWritten(WebDavPath(Uuid.random(), listOf("DCIM", "a.jpg")), WrittenAs.FILE)
        indexer.notifyWritten(LocalPath.build("/storage/emulated/0/Android/data/com.other/a.jpg"), WrittenAs.FILE)
        indexer.notifyWritten(LocalPath.build("/data/user/0/eu.darken.butler/files/a.jpg"), WrittenAs.FILE)
        indexer.notifyWritten(shared(".1a2b3c4d.part.a.jpg"), WrittenAs.FILE)
        indexer.notifyWritten(shared("a.jpg.butler-save-tmp-1a2b3c4d"), WrittenAs.FILE_OR_DIRECTORY)
        settle()

        scanner.batches shouldBe emptyList()
        coVerify(exactly = 0) { gateway.lookup(any(), any<LookupOptions>()) }
    }

    @Test
    fun `turned off, nothing is scanned, also not what was queued before`() = runTest {
        val indexer = createIndexer()

        indexer.notifyWritten(shared("queued.jpg"), WrittenAs.FILE)
        enabled.value = false
        runCurrent()
        indexer.notifyWritten(shared("later.jpg"), WrittenAs.FILE)
        settle()

        scanner.batches shouldBe emptyList()
    }

    @Test
    fun `turned off between batches, the remaining batches are dropped`() = runTest {
        val indexer = createIndexer()
        scanner.onScan = {
            enabled.value = false
            MediaScanner.Result(requested = it.size, completed = it.size, indexed = it.size)
        }

        (1..250).forEach { indexer.notifyWritten(shared("$it.jpg"), WrittenAs.FILE) }
        settle()

        scanner.batches.size shouldBe 1
    }

    @Test
    fun `a failing or timed out scan does not stop later batches`() = runTest {
        val indexer = createIndexer()
        var calls = 0
        scanner.onScan = {
            when (calls++) {
                0 -> throw IOException("scanner gone")
                1 -> MediaScanner.Result(requested = it.size, completed = 3, indexed = 3)
                else -> MediaScanner.Result(requested = it.size, completed = 0, indexed = 0, error = IOException("x"))
            }
        }

        (1..250).forEach { indexer.notifyWritten(shared("$it.jpg"), WrittenAs.FILE) }
        settle()
        scanner.batches.size shouldBe 3

        scanner.onScan = { MediaScanner.Result(requested = it.size, completed = it.size, indexed = it.size) }
        indexer.notifyWritten(shared("next.jpg"), WrittenAs.FILE)
        settle()
        scanner.batches.last() shouldBe listOf("/storage/emulated/0/DCIM/next.jpg")
    }

    @Test
    fun `a path written again during its scan is scanned again`() = runTest {
        val indexer = createIndexer()
        val release = CompletableDeferred<Unit>()
        scanner.onScan = {
            if (scanner.batches.size == 1) release.await()
            MediaScanner.Result(requested = it.size, completed = it.size, indexed = it.size)
        }

        indexer.notifyWritten(shared("a.jpg"), WrittenAs.FILE)
        advanceTimeBy(2.seconds)
        scanner.batches.size shouldBe 1

        indexer.notifyWritten(shared("a.jpg"), WrittenAs.FILE)
        release.complete(Unit)
        settle()

        scanner.batches shouldContainExactly listOf(
            listOf("/storage/emulated/0/DCIM/a.jpg"),
            listOf("/storage/emulated/0/DCIM/a.jpg"),
        )
    }

    @Test
    fun `a moved directory is scanned file by file`() = runTest {
        val dir = shared("Trip")
        coEvery { gateway.lookup(dir, any<LookupOptions>()) } returns lookup(dir, FileType.DIRECTORY)
        coEvery { gateway.walk(dir, any(), any<APathGateway.WalkOptions<LocalPath, LocalPathLookup>>()) } returns flowOf(
            lookup(dir.child("a.jpg"), FileType.FILE),
            lookup(dir.child("Day 2"), FileType.DIRECTORY),
            lookup(dir.child("Day 2", "b.mp4"), FileType.FILE),
            lookup(dir.child("link.jpg"), FileType.SYMBOLIC_LINK),
            lookup(dir.child(".1a2b3c4d.part.c.jpg"), FileType.FILE),
        )
        val indexer = createIndexer()

        indexer.notifyWritten(dir, WrittenAs.FILE_OR_DIRECTORY)
        settle()

        scanner.scanned shouldContainExactly listOf(
            "/storage/emulated/0/DCIM/Trip/a.jpg",
            "/storage/emulated/0/DCIM/Trip/Day 2/b.mp4",
        )
    }

    @Test
    fun `a moved file is looked up and a vanished one is dropped`() = runTest {
        val moved = shared("moved.jpg")
        val gone = shared("gone.jpg")
        val broken = shared("broken.jpg")
        coEvery { gateway.lookup(moved, any<LookupOptions>()) } returns lookup(moved, FileType.FILE)
        coEvery { gateway.lookup(gone, any<LookupOptions>()) } returns LocalPathLookup.unknown(gone)
        coEvery { gateway.lookup(broken, any<LookupOptions>()) } throws IOException("no route")
        val indexer = createIndexer()

        indexer.notifyWritten(moved, WrittenAs.FILE_OR_DIRECTORY)
        indexer.notifyWritten(gone, WrittenAs.FILE_OR_DIRECTORY)
        indexer.notifyWritten(broken, WrittenAs.FILE_OR_DIRECTORY)
        settle()

        scanner.scanned shouldContainExactly listOf("/storage/emulated/0/DCIM/moved.jpg")
    }

    @Test
    fun `results expand only directories without reported contents`() = runTest {
        val copiedDir = shared("Copied")
        val movedDir = shared("Moved")
        coEvery { gateway.lookup(movedDir, any<LookupOptions>()) } returns lookup(movedDir, FileType.DIRECTORY)
        coEvery { gateway.walk(movedDir, any(), any<APathGateway.WalkOptions<LocalPath, LocalPathLookup>>()) } returns
            flowOf(lookup(movedDir.child("inside.jpg"), FileType.FILE))
        val indexer = createIndexer()

        indexer.notifyWritten(
            listOf(
                lookup(copiedDir, FileType.DIRECTORY),
                lookup(copiedDir.child("a.jpg"), FileType.FILE),
                lookup(movedDir, FileType.DIRECTORY),
                lookup(shared("link.jpg"), FileType.SYMBOLIC_LINK),
            )
        )
        settle()

        scanner.scanned shouldContainExactlyInAnyOrder listOf(
            "/storage/emulated/0/DCIM/Copied/a.jpg",
            "/storage/emulated/0/DCIM/Moved/inside.jpg",
        )
        coVerify(exactly = 0) { gateway.lookup(copiedDir, any<LookupOptions>()) }
    }

    @Test
    fun `a cancellation from inside the gateway does not end the worker`() = runTest {
        val leased = shared("leased.jpg")
        coEvery { gateway.lookup(leased, any<LookupOptions>()) } throws CancellationException("lease cancelled")
        val indexer = createIndexer()

        indexer.notifyWritten(leased, WrittenAs.FILE_OR_DIRECTORY)
        indexer.notifyWritten(shared("same-round.jpg"), WrittenAs.FILE)
        settle()
        scanner.scanned shouldContainExactly listOf("/storage/emulated/0/DCIM/same-round.jpg")

        indexer.notifyWritten(shared("next-round.jpg"), WrittenAs.FILE)
        settle()
        scanner.batches.last() shouldBe listOf("/storage/emulated/0/DCIM/next-round.jpg")
    }

    @Test
    fun `a cancellation from inside the scanner does not end the worker`() = runTest {
        val indexer = createIndexer()
        var calls = 0
        scanner.onScan = {
            if (calls++ == 0) throw CancellationException("scanner connection cancelled")
            MediaScanner.Result(requested = it.size, completed = it.size, indexed = it.size)
        }

        (1..150).forEach { indexer.notifyWritten(shared("$it.jpg"), WrittenAs.FILE) }
        settle()
        scanner.batches.map { it.size } shouldBe listOf(100, 50)

        indexer.notifyWritten(shared("next.jpg"), WrittenAs.FILE)
        settle()
        scanner.batches.last() shouldBe listOf("/storage/emulated/0/DCIM/next.jpg")
    }

    @Test
    fun `a failing round does not end the worker`() = runTest {
        val indexer = createIndexer()
        every { settings.isEnabled } returns mockk<DataStoreValue<Boolean>> {
            every { flow } returns kotlinx.coroutines.flow.flow<Boolean> { throw CancellationException("store gone") }
        }
        indexer.notifyWritten(shared("a.jpg"), WrittenAs.FILE)
        settle()
        scanner.batches shouldBe emptyList()

        every { settings.isEnabled } returns mockk<DataStoreValue<Boolean>> { every { flow } returns enabled }
        indexer.notifyWritten(shared("b.jpg"), WrittenAs.FILE)
        settle()
        scanner.scanned shouldContainExactly listOf("/storage/emulated/0/DCIM/b.jpg")
    }
}
