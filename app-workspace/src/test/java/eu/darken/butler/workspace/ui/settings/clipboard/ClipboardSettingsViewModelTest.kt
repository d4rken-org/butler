package eu.darken.butler.workspace.ui.settings.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.workspace.core.clipboard.ClipboardSettings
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
import testhelpers.coroutine.TestDispatcherProvider

class ClipboardSettingsViewModelTest : BaseTest() {

    private val written = mutableListOf<Boolean?>()
    private lateinit var removeOnPaste: DataStoreValue<Boolean>

    // The stored value starts opposite to the request, so a write that keeps it unchanged can't pass.
    private fun createVM(pro: Boolean, stored: Boolean): ClipboardSettingsViewModel {
        val storedValue = mockk<DataStoreValue<Boolean>>().apply {
            every { flow } returns flowOf(stored)
            coEvery { update(any()) } answers {
                val new = firstArg<(Boolean) -> Boolean?>()(stored)
                written += new
                DataStoreValue.Updated(old = stored, new = new ?: stored)
            }
        }
        removeOnPaste = storedValue
        val settings = mockk<ClipboardSettings>().apply {
            every { removeOnPaste } returns storedValue
            every { maxItems } returns mockk<DataStoreValue<Int>>().apply { every { flow } returns flowOf(3) }
        }
        return ClipboardSettingsViewModel(
            dispatcherProvider = TestDispatcherProvider(),
            clipboardSettings = settings,
            upgradeRepo = mockk<UpgradeRepo>().apply {
                val info = mockk<UpgradeRepo.Info>().apply { every { isPro } returns pro }
                every { upgradeInfo } returns MutableStateFlow(info)
            },
        )
    }

    @Test
    fun `a free user can turn remove-on-paste off`() = runTest {
        createVM(pro = false, stored = true).setRemoveOnPaste(false)

        written shouldBe listOf(false)
    }

    @Test
    fun `a free user cannot turn remove-on-paste on`() = runTest {
        createVM(pro = false, stored = false).setRemoveOnPaste(true)

        coVerify(exactly = 0) { removeOnPaste.update(any()) }
        written shouldBe emptyList()
    }

    @Test
    fun `a Pro user can turn remove-on-paste on`() = runTest {
        createVM(pro = true, stored = false).setRemoveOnPaste(true)

        written shouldBe listOf(true)
    }
}
