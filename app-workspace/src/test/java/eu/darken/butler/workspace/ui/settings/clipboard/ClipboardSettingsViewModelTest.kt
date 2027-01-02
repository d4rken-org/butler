package eu.darken.butler.workspace.ui.settings.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.workspace.core.clipboard.ClipboardSettings
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider
import testhelpers.entitlement.TestEntitlement

class ClipboardSettingsViewModelTest : BaseTest() {

    private val written = mutableListOf<Any?>()

    private fun <T> recording(stored: T) = mockk<DataStoreValue<T>>().apply {
        every { flow } returns flowOf(stored)
        coEvery { update(any()) } answers {
            val new = firstArg<(T) -> T?>()(stored)
            written += new
            DataStoreValue.Updated(old = stored, new = new ?: stored)
        }
    }

    /** [pro] null is no answer yet: the display is loading and a decision is unresolved. */
    private fun createVM(pro: Boolean?, removeOnPaste: Boolean = true, maxItems: Int = 3) = ClipboardSettingsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        clipboardSettings = mockk<ClipboardSettings>().apply {
            every { this@apply.removeOnPaste } returns recording(removeOnPaste)
            every { this@apply.maxItems } returns recording(maxItems)
        },
        proDisplay = TestEntitlement.display(if (pro == null) TestEntitlement.loadingView() else TestEntitlement.view(pro)),
        proGate = TestEntitlement.gate(if (pro == null) TestEntitlement.unresolved() else TestEntitlement.decision(pro)),
    )

    @Test
    fun `without Pro the free defaults show, not the stored values`() = runTest {
        for (pro in listOf(false, null)) {
            val state = createVM(pro = pro, removeOnPaste = false, maxItems = 10).state.filterNotNull().first()

            state.removeOnPaste shouldBe true
            state.maxItems shouldBe 3
            state.isUpgraded shouldBe false
        }
    }

    @Test
    fun `a Pro user sees the stored values`() = runTest {
        val state = createVM(pro = true, removeOnPaste = false, maxItems = 10).state.filterNotNull().first()

        state.removeOnPaste shouldBe false
        state.maxItems shouldBe 10
        state.isUpgraded shouldBe true
    }

    @Test
    fun `a Pro user's changes are stored`() = runTest {
        val vm = createVM(pro = true)
        vm.setRemoveOnPaste(false)
        vm.setMaxItems(10)

        written shouldBe listOf(false, 10)
    }

    @Test
    fun `taps without Pro leave the stored values alone`() = runTest {
        val vm = createVM(pro = false)
        vm.setRemoveOnPaste(false)
        vm.setMaxItems(10)

        written shouldBe emptyList()
    }
}
