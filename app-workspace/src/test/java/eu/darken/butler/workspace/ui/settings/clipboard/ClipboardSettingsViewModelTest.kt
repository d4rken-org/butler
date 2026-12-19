package eu.darken.butler.workspace.ui.settings.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.workspace.core.clipboard.ClipboardSettings
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider

class ClipboardSettingsViewModelTest : BaseTest() {

    private val written = mutableListOf<Boolean?>()

    private fun createVM(pro: Boolean, stored: Boolean) = ClipboardSettingsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        clipboardSettings = mockk<ClipboardSettings>().apply {
            every { removeOnPaste } returns mockk<DataStoreValue<Boolean>>().apply {
                every { flow } returns flowOf(stored)
                coEvery { update(any()) } answers {
                    val new = firstArg<(Boolean) -> Boolean?>()(stored)
                    written += new
                    DataStoreValue.Updated(old = stored, new = new ?: stored)
                }
            }
            every { maxItems } returns mockk<DataStoreValue<Int>>().apply { every { flow } returns flowOf(3) }
        },
        upgradeRepo = mockk<UpgradeRepo>().apply {
            val info = mockk<UpgradeRepo.Info>().apply { every { isPro } returns pro }
            every { upgradeInfo } returns MutableStateFlow(info)
        },
    )

    @Test
    fun `without Pro the row shows the free default, not the stored value`() = runTest {
        createVM(pro = false, stored = false).state.filterNotNull().first().removeOnPaste shouldBe true
    }

    @Test
    fun `with Pro the row shows the stored value`() = runTest {
        createVM(pro = true, stored = false).state.filterNotNull().first().removeOnPaste shouldBe false
    }

    @Test
    fun `a Pro user's change is stored`() = runTest {
        createVM(pro = true, stored = true).setRemoveOnPaste(false)

        written shouldBe listOf(false)
    }

    @Test
    fun `without Pro a late tap leaves the stored value alone either way`() = runTest {
        createVM(pro = false, stored = false).setRemoveOnPaste(true)
        createVM(pro = false, stored = true).setRemoveOnPaste(false)

        written shouldBe emptyList()
    }
}
