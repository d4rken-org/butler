package eu.darken.butler.upgrade.core

import dagger.Lazy
import eu.darken.butler.main.core.CurriculumVitae
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import kotlin.system.measureTimeMillis

class UpgradeDiagnosticsGplayTest : BaseTest() {

    private val proHistory = CurriculumVitae.ProHistory(
        lastState = CurriculumVitae.ProState.PURCHASED,
        graceEngagedCount = 2,
        graceEngagedLast = null,
        proLostCount = 0,
        proLostLast = null,
    )

    private fun create(
        billingInfo: suspend () -> String = { "store=ok" },
        history: suspend () -> CurriculumVitae.ProHistory = { proHistory },
    ) = UpgradeDiagnosticsGplay(
        billing = Lazy { FakePlayBilling().apply { diagnosticsAnswer = billingInfo } },
        curriculumVitae = mockk<CurriculumVitae>().apply { coEvery { proHistory() } coAnswers { history() } },
    )

    @Test
    fun `both records ride along so a complaint arrives with both`() = runTest {
        create().debugInfo() shouldBe "Billing(store=ok), ProHistory=$proHistory"
    }

    @Test
    fun `a failing billing read keeps the history line`() = runTest {
        create(billingInfo = { throw IllegalStateException("boom") }).debugInfo() shouldBe
            "Billing(unavailable), ProHistory=$proHistory"
    }

    @Test
    fun `a failing history read keeps the billing line`() = runTest {
        create(history = { throw IllegalStateException("boom") }).debugInfo() shouldBe
            "Billing(store=ok), ProHistory=unavailable"
    }

    @Test
    fun `each read is bounded on its own`(): Unit = runBlocking {
        val diagnostics = create(
            billingInfo = { withContext(Dispatchers.IO) { awaitCancellation() } },
            history = { withContext(Dispatchers.IO) { awaitCancellation() } },
        ).apply { timeoutMs = 100L }

        var info = ""
        val took = measureTimeMillis { info = diagnostics.debugInfo() }

        info shouldBe "Billing(unavailable), ProHistory=unavailable"
        took shouldBeLessThan 2_000L
    }

    @Test
    fun `cancellation is not swallowed`() = runTest {
        shouldThrow<CancellationException> {
            create(billingInfo = { throw CancellationException("gone") }).debugInfo()
        }
    }
}
