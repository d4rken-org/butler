package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import kotlin.time.Instant

class ClipboardSettingsEntitlementTest : BaseTest() {

    private class FakeInfo(
        override val isPro: Boolean,
        override val isSettled: Boolean = true,
        override val error: Throwable? = null,
    ) : UpgradeRepo.Info {
        override val type = UpgradeRepo.Type.FOSS
        override val upgradedAt: Instant? = null
    }

    private fun settings(stored: Boolean) = mockk<ClipboardSettings>().apply {
        every { removeOnPaste } returns mockk<DataStoreValue<Boolean>>().apply { every { flow } returns flowOf(stored) }
    }

    private fun upgradeRepo(info: MutableStateFlow<UpgradeRepo.Info>) = mockk<UpgradeRepo>().apply {
        every { upgradeInfo } returns info
        coEvery { refresh() } returns Unit
    }

    @Test
    fun `the free default is on`() {
        ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT shouldBe true
    }

    @Test
    fun `a stored default needs no entitlement check`() = runTest {
        val repo = mockk<UpgradeRepo>()

        settings(stored = true).effectiveRemoveOnPaste(repo) shouldBe true

        verify { repo wasNot Called }
    }

    @Test
    fun `a settled free user gets the free default right away`() = runTest {
        val repo = upgradeRepo(MutableStateFlow(FakeInfo(isPro = false)))

        settings(stored = false).effectiveRemoveOnPaste(repo) shouldBe true

        currentTime shouldBe 0
        coVerify(exactly = 0) { repo.refresh() }
    }

    @Test
    fun `a Pro user keeps the stored opt-out`() = runTest {
        settings(stored = false).effectiveRemoveOnPaste(upgradeRepo(MutableStateFlow(FakeInfo(isPro = true)))) shouldBe false
    }

    @Test
    fun `while billing settles, the outcome decides`() = runTest {
        val info = MutableStateFlow<UpgradeRepo.Info>(FakeInfo(isPro = false, isSettled = false))
        val result = async { settings(stored = false).effectiveRemoveOnPaste(upgradeRepo(info)) }
        runCurrent()

        info.value = FakeInfo(isPro = true)

        result.await() shouldBe false
    }

    @Test
    fun `billing that never settles gives the free default`() = runTest {
        val info = MutableStateFlow<UpgradeRepo.Info>(FakeInfo(isPro = false, isSettled = false))

        settings(stored = false).effectiveRemoveOnPaste(upgradeRepo(info)) shouldBe true
    }

    @Test
    fun `billing that settles as free gives the free default`() = runTest {
        val info = MutableStateFlow<UpgradeRepo.Info>(FakeInfo(isPro = false, isSettled = false))
        val result = async { settings(stored = false).effectiveRemoveOnPaste(upgradeRepo(info)) }
        runCurrent()

        info.value = FakeInfo(isPro = false)

        result.await() shouldBe true
    }
}
