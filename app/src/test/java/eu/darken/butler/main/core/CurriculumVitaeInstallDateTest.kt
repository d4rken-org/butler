package eu.darken.butler.main.core

import eu.darken.butler.main.core.CurriculumVitae.Companion.purchasedAt
import eu.darken.butler.main.core.CurriculumVitae.Companion.resolveInstalledAt
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CurriculumVitaeInstallDateTest : BaseTest() {

    private val purchase = Instant.parse("2023-03-28T17:14:16Z")
    private val firstInstall = Instant.parse("2024-05-01T10:00:00Z")
    private val reinstall = Instant.parse("2025-09-08T14:49:48Z")

    @Test
    fun `fresh install takes the system install time`() {
        resolveInstalledAt(saved = null, system = reinstall, purchase = null) shouldBe reinstall
    }

    @Test
    fun `restored date beats the newer install time of a reinstall`() {
        resolveInstalledAt(saved = firstInstall, system = reinstall, purchase = null) shouldBe firstInstall
    }

    @Test
    fun `earlier purchase back-dates the install`() {
        resolveInstalledAt(saved = reinstall, system = reinstall, purchase = purchase) shouldBe purchase
        resolveInstalledAt(saved = null, system = reinstall, purchase = purchase) shouldBe purchase
    }

    @Test
    fun `later purchase never moves the date forward`() {
        val later = Instant.parse("2026-01-01T00:00:00Z")
        resolveInstalledAt(saved = firstInstall, system = reinstall, purchase = later) shouldBe firstInstall
    }

    @Test
    fun `epoch zero counts as unknown`() {
        val epoch = Instant.fromEpochMilliseconds(0)
        resolveInstalledAt(saved = epoch, system = reinstall, purchase = null) shouldBe reinstall
        resolveInstalledAt(saved = epoch, system = reinstall, purchase = purchase) shouldBe purchase
        resolveInstalledAt(saved = null, system = epoch, purchase = null) shouldBe null
    }

    @Test
    fun `nothing known stays unknown`() {
        resolveInstalledAt(saved = null, system = null, purchase = null) shouldBe null
    }

    @Test
    fun `purchase date comes from the first settled view`() = runTest {
        val views = flowOf(
            TestEntitlement.loadingView(),
            TestEntitlement.proView(upgradedAtMs = purchase.toEpochMilliseconds()),
        )
        purchasedAt(views, 5.seconds) shouldBe purchase
    }

    @Test
    fun `no settled view in time gives no purchase date`() = runTest {
        val views = flow {
            emit(TestEntitlement.loadingView())
            awaitCancellation()
        }
        purchasedAt(views, 5.seconds) shouldBe null
    }

    @Test
    fun `settled free user has no purchase date`() = runTest {
        purchasedAt(flowOf(TestEntitlement.freeView()), 5.seconds) shouldBe null
    }
}
