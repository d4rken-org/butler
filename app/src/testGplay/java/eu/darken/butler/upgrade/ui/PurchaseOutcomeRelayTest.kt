package eu.darken.butler.upgrade.ui

import eu.darken.butler.upgrade.core.FakePlayBilling
import eu.darken.entitlement.play.PurchaseOutcome
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.coroutine.runTest2

class PurchaseOutcomeRelayTest : BaseTest() {

    private fun cancelled(launchId: Long?) = PurchaseOutcome(launchId, PurchaseOutcome.Kind.Cancelled)

    private fun TestScope.relay(billing: FakePlayBilling) = PurchaseOutcomeRelay(backgroundScope, billing)

    private fun TestScope.send(billing: FakePlayBilling, vararg outcomes: PurchaseOutcome) {
        outcomes.forEach { billing.outcomes.trySend(it) }
        runCurrent()
    }

    // A claimer that keeps collecting; the returned list fills as outcomes arrive.
    private fun TestScope.collect(relay: PurchaseOutcomeRelay, launchId: Long): List<PurchaseOutcome> {
        val received = mutableListOf<PurchaseOutcome>()
        backgroundScope.launch { relay.claim(launchId).collect { received += it } }
        runCurrent()
        return received
    }

    // What a claim gets right now; the claimer stops afterwards, so it can't take later outcomes.
    private fun TestScope.claimNow(relay: PurchaseOutcomeRelay, launchId: Long): List<PurchaseOutcome> {
        val received = mutableListOf<PurchaseOutcome>()
        val claimer = backgroundScope.launch { relay.claim(launchId).collect { received += it } }
        runCurrent()
        claimer.cancel()
        return received
    }

    @Test
    fun `an outcome that arrived before the claim is delivered to it`() = runTest2 {
        val billing = FakePlayBilling()
        val relay = relay(billing)

        send(billing, cancelled(1L), cancelled(2L))

        claimNow(relay, launchId = 2L) shouldBe listOf(cancelled(2L))
    }

    @Test
    fun `each outcome is delivered once, even with two claimers`() = runTest2 {
        val billing = FakePlayBilling()
        val relay = relay(billing)
        val first = collect(relay, launchId = 5L)
        val second = collect(relay, launchId = 5L)

        send(billing, cancelled(5L))

        (first + second) shouldBe listOf(cancelled(5L))
    }

    @Test
    fun `a claimer only gets its own launch's outcomes, the rest stay held for their owners`() = runTest2 {
        val billing = FakePlayBilling()
        val relay = relay(billing)
        val received = collect(relay, launchId = 2L)

        send(billing, cancelled(1L), cancelled(2L))

        received shouldBe listOf(cancelled(2L))
        claimNow(relay, launchId = 1L) shouldBe listOf(cancelled(1L))
    }

    @Test
    fun `an outcome without a launch id is dropped, not held`() = runTest2 {
        val billing = FakePlayBilling()
        val relay = relay(billing)

        // 16 named plus one unnamed: if the unnamed one were held, it would push out the oldest named one.
        send(billing, cancelled(1L), cancelled(null), *Array(15) { cancelled(it + 2L) })

        claimNow(relay, launchId = 1L) shouldBe listOf(cancelled(1L))
        claimNow(relay, launchId = 16L) shouldBe listOf(cancelled(16L))
    }

    @Test
    fun `more than 16 unclaimed outcomes drop the oldest`() = runTest2 {
        val billing = FakePlayBilling()
        val relay = relay(billing)

        send(billing, *Array(17) { cancelled(it.toLong()) })

        claimNow(relay, launchId = 0L).shouldBeEmpty()
        claimNow(relay, launchId = 1L) shouldBe listOf(cancelled(1L))
        claimNow(relay, launchId = 16L) shouldBe listOf(cancelled(16L))
    }
}
