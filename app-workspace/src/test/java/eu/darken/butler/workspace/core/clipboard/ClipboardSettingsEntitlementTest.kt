package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.workspace.core.Workspace
import io.kotest.matchers.shouldBe
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.currentTime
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

    private fun settings(removeOnPaste: Boolean = true, maxItems: Int = 3) = mockk<ClipboardSettings>().apply {
        every { this@apply.removeOnPaste } returns mockk<DataStoreValue<Boolean>>().apply {
            every { flow } returns flowOf(removeOnPaste)
        }
        every { this@apply.maxItems } returns mockk<DataStoreValue<Int>>().apply { every { flow } returns flowOf(maxItems) }
    }

    private fun upgradeRepo(info: UpgradeRepo.Info) = mockk<UpgradeRepo>().apply {
        every { upgradeInfo } returns MutableStateFlow(info)
    }

    private val confirmedFree = FakeInfo(isPro = false)
    private val pro = FakeInfo(isPro = true)
    private val unsettled = FakeInfo(isPro = false, isSettled = false)
    private val failed = FakeInfo(isPro = false, error = IllegalStateException("billing"))

    @Test
    fun `the free defaults are remove-on-paste on and three clips`() {
        ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT shouldBe true
        ClipboardSettings.MAX_ITEMS_FREE_DEFAULT shouldBe 3
    }

    @Test
    fun `a stored default needs no entitlement check`() = runTest {
        val repo = mockk<UpgradeRepo>()

        settings(removeOnPaste = true).effectiveRemoveOnPaste(repo) shouldBe true
        settings(maxItems = 3).effectiveMaxItems(repo) shouldBe 3

        verify { repo wasNot Called }
    }

    @Test
    fun `a confirmed free user gets the free defaults right away`() = runTest {
        settings(removeOnPaste = false).effectiveRemoveOnPaste(upgradeRepo(confirmedFree)) shouldBe true
        settings(maxItems = 10).effectiveMaxItems(upgradeRepo(confirmedFree)) shouldBe 3
        currentTime shouldBe 0
    }

    @Test
    fun `a Pro user keeps the stored values`() = runTest {
        settings(removeOnPaste = false).effectiveRemoveOnPaste(upgradeRepo(pro)) shouldBe false
        settings(maxItems = 10).effectiveMaxItems(upgradeRepo(pro)) shouldBe 10
    }

    @Test
    fun `an unknown or failed lookup keeps the stored values`() = runTest {
        for (info in listOf(unsettled, failed)) {
            settings(removeOnPaste = false).effectiveRemoveOnPaste(upgradeRepo(info)) shouldBe false
            settings(maxItems = 10).effectiveMaxItems(upgradeRepo(info)) shouldBe 10
        }
    }

    @Test
    fun `the clipboard keeps the free default number of clips for a confirmed free user`() = runTest {
        val repo = ClipboardRepo(settings(maxItems = 10), upgradeRepo(confirmedFree))

        repeat(5) { repo.add(ClipboardClip.Text(origin = Workspace.Id(), content = "clip $it")) }

        repo.state.first().entries.size shouldBe 3
    }

    @Test
    fun `a pasted copy is removed while remove-after-paste applies`() = runTest {
        val repo = ClipboardRepo(settings(removeOnPaste = false), upgradeRepo(confirmedFree))
        val clip = ClipboardClip.Text(origin = Workspace.Id(), content = "snippet")
        repo.add(clip)

        repo.consumeAfterPaste(clip)

        repo.state.first().entries shouldBe emptyList()
    }

    @Test
    fun `a Pro user's opt-out keeps a pasted copy`() = runTest {
        val repo = ClipboardRepo(settings(removeOnPaste = false), upgradeRepo(pro))
        val clip = ClipboardClip.Text(origin = Workspace.Id(), content = "snippet")
        repo.add(clip)

        repo.consumeAfterPaste(clip)

        repo.state.first().entries shouldBe listOf(clip)
    }

    @Test
    fun `a cut clip is left for the move that uses it up`() = runTest {
        val repo = ClipboardRepo(settings(removeOnPaste = true), upgradeRepo(confirmedFree))
        val clip = ClipboardClip.Paths(
            origin = Workspace.Id(),
            paths = emptyList(),
            mode = ClipboardClip.Paths.Mode.CUT,
        )
        repo.add(clip)

        repo.consumeAfterPaste(clip)

        repo.state.first().entries shouldBe listOf(clip)
    }
}
