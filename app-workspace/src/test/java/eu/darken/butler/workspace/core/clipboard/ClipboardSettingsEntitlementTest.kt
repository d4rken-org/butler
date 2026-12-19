package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class ClipboardSettingsEntitlementTest : BaseTest() {

    private lateinit var stored: DataStoreValue<Boolean>

    private fun settings(value: Boolean) = mockk<ClipboardSettings>().apply {
        stored = mockk<DataStoreValue<Boolean>>().apply { every { flow } returns flowOf(value) }
        every { removeOnPaste } returns stored
    }

    private fun upgradeRepo(pro: Boolean) = mockk<UpgradeRepo>().apply {
        val info = mockk<UpgradeRepo.Info>().apply {
            every { isPro } returns pro
            every { isSettled } returns true
            every { error } returns null
        }
        every { upgradeInfo } returns MutableStateFlow(info)
        coEvery { refresh() } returns Unit
    }

    @Test
    fun `without Pro a stored opt-out falls back to the free default`() = runTest {
        settings(value = false).effectiveRemoveOnPaste(upgradeRepo(pro = false)) shouldBe
            ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT
    }

    @Test
    fun `with Pro the stored opt-out applies`() = runTest {
        settings(value = false).effectiveRemoveOnPaste(upgradeRepo(pro = true)) shouldBe false
    }

    @Test
    fun `the gate never writes the stored value`() = runTest {
        settings(value = false).effectiveRemoveOnPaste(upgradeRepo(pro = false))

        coVerify(exactly = 0) { stored.update(any()) }
    }
}
