package eu.darken.butler.upgrade.core

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.ProBasis
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.Source
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlin.time.Instant

// Against the real UpgradeRepoFoss, on real dispatchers like UpgradeRepoFossTest: the adapter's answers depend on how
// the repo's shared flow settles after a failed read.
class FossProAdapterTest : BaseTest() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach
    fun teardown() = scope.cancel()

    private val record = FossUpgrade(
        upgradedAt = Instant.fromEpochMilliseconds(1_000),
        upgradeType = FossUpgrade.Type.GITHUB_SPONSORS,
    )

    private var foregroundStart: (() -> Unit)? = null

    private fun create(
        cacheFlow: Flow<FossUpgrade?>,
        hasRecord: suspend () -> Boolean = { false },
    ): FossProAdapter {
        val value = mockk<DataStoreValue<FossUpgrade?>>().apply { every { flow } returns cacheFlow }
        val cache = mockk<FossCache>().apply {
            every { upgrade } returns value
            coEvery { hasUpgradeRecord() } coAnswers { hasRecord() }
        }
        val repo = UpgradeRepoFoss(appScope = scope, fossCache = cache, webpageTool = mockk())
        return FossProAdapter(scope, repo) { foregroundStart = it }
    }

    private suspend fun FossProAdapter.settled() = withTimeout(5_000) { views.first { it.settled } }

    @Test
    fun `nothing read yet is Loading, and decide waits for the first read`(): Unit = runBlocking {
        val gate = MutableStateFlow<FossUpgrade?>(null)
        val released = CompletableLatch()
        val adapter = create(flow {
            released.await()
            emit(gate.value)
        })

        adapter.snapshot().entitlement shouldBe Entitlement.Free(FreeBasis.Loading)
        adapter.snapshot().historyKnown shouldBe false

        released.open()
        adapter.decide().shouldBeInstanceOf<ProDecision.Denied>()
    }

    @Test
    fun `a stored record is Pro with its date`(): Unit = runBlocking {
        val adapter = create(flow { emit(record) })

        val view = adapter.settled()
        view.entitlement shouldBe Entitlement.Pro(ProBasis.Unlocked)
        view.upgradedAtMs shouldBe 1_000L
        view.source shouldBe Source.FOSS
        adapter.decide().shouldBeInstanceOf<ProDecision.Granted>()
    }

    @Test
    fun `no record is a decided free`(): Unit = runBlocking {
        val adapter = create(flow { emit(null) })

        adapter.settled().entitlement shouldBe Entitlement.Free(FreeBasis.NoHistory)
        adapter.decide().shouldBeInstanceOf<ProDecision.Denied>()
    }

    @Test
    fun `an undecodable record still unlocks, without an invented date`(): Unit = runBlocking {
        val adapter = create(flow { throw IOException("undecodable") }, hasRecord = { true })

        val view = adapter.settled()
        view.entitlement.isPro shouldBe true
        view.upgradedAtMs shouldBe null
        adapter.decide().shouldBeInstanceOf<ProDecision.Granted>()
    }

    @Test
    fun `a failed read with a failed record probe is unresolved, not free`(): Unit = runBlocking {
        val adapter = create(flow { throw IOException("read failed") }, hasRecord = { throw IOException("probe failed") })

        adapter.settled().historyKnown shouldBe false
        adapter.decide().shouldBeInstanceOf<ProDecision.Unresolved>()
    }

    @Test
    fun `an unresolved decision re-reads, and the record arrives`(): Unit = runBlocking {
        val reads = AtomicInteger()
        val adapter = create(flow {
            if (reads.getAndIncrement() == 0) throw IOException("first read failed")
            emit(record)
        })

        adapter.settled()
        adapter.decide().shouldBeInstanceOf<ProDecision.Unresolved>()

        withTimeout(5_000) { adapter.views.first { it.entitlement.isPro } }
        adapter.decide().shouldBeInstanceOf<ProDecision.Granted>()
    }

    @Test
    fun `coming to the foreground re-reads after a failed read`(): Unit = runBlocking {
        val reads = AtomicInteger()
        val adapter = create(flow {
            if (reads.getAndIncrement() == 0) throw IOException("first read failed")
            emit(null)
        })
        adapter.settled()

        foregroundStart!!.invoke()

        withTimeout(5_000) { adapter.views.first { it.historyKnown } }.entitlement shouldBe
            Entitlement.Free(FreeBasis.NoHistory)
    }

    @Test
    fun `Pro seen before a failed read stays Pro`(): Unit = runBlocking {
        val adapter = create(flow {
            emit(record)
            throw IOException("later read failed")
        })

        adapter.settled()
        withTimeout(5_000) { adapter.views.first { it.entitlement.isPro } }
        adapter.decide().shouldBeInstanceOf<ProDecision.Granted>()
    }

    @Test
    fun `a failed read that still unlocks is re-read on foreground, and the date comes back`(): Unit = runBlocking {
        val reads = AtomicInteger()
        val adapter = create(
            cacheFlow = flow {
                if (reads.getAndIncrement() == 0) throw IOException("undecodable for now")
                emit(record)
            },
            hasRecord = { true },
        )
        adapter.settled().upgradedAtMs shouldBe null

        foregroundStart!!.invoke()
        withTimeout(5_000) { adapter.views.first { it.upgradedAtMs == 1_000L } }
        adapter.decide().shouldBeInstanceOf<ProDecision.Granted>()

        // Healthy again: the next foreground doesn't read again.
        foregroundStart!!.invoke()
        delay(200)
        reads.get() shouldBe 2
    }

    @Test
    fun `the first frame doesn't wait longer than its bound for a read that never comes`(): Unit = runBlocking {
        val adapter = create(flow { awaitCancellation() })

        val took = measureTimeMillis { adapter.firstFrame().settled shouldBe false }

        took shouldBeLessThan 2_000L
    }

    @Test
    fun `a decision without any read comes back unresolved after the deadline`(): Unit = runBlocking {
        val adapter = create(flow { awaitCancellation() })

        adapter.decide().shouldBeInstanceOf<ProDecision.Unresolved>()
    }

    private class CompletableLatch {
        private val open = MutableStateFlow(false)
        fun open() {
            open.value = true
        }

        suspend fun await() {
            open.first { it }
        }
    }
}
