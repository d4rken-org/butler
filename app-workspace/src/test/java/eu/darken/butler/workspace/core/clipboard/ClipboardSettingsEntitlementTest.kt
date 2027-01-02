package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.workspace.core.Workspace
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.testing.FakeProDisplay
import eu.darken.entitlement.testing.FakeProGate
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement

class ClipboardSettingsEntitlementTest : BaseTest() {

    private fun settings(removeOnPaste: Boolean = true, maxItems: Int = 3) = mockk<ClipboardSettings>().apply {
        every { this@apply.removeOnPaste } returns mockk<DataStoreValue<Boolean>>().apply {
            every { flow } returns flowOf(removeOnPaste)
        }
        every { this@apply.maxItems } returns mockk<DataStoreValue<Int>>().apply { every { flow } returns flowOf(maxItems) }
    }

    private class Setup(val repo: ClipboardRepo, val gate: FakeProGate, val display: FakeProDisplay)

    // The gate and the display move separately on purpose: in production the display can already say "free" while a
    // decision is still unresolved.
    private fun CoroutineScope.setup(
        settings: ClipboardSettings,
        decision: ProDecision,
        view: EntitlementView = decision.view,
    ): Setup {
        val gate = TestEntitlement.gate(decision)
        val display = TestEntitlement.display(view)
        return Setup(ClipboardRepo(settings, gate, ClipboardVisibleLimit(this, settings, display)), gate, display)
    }

    private fun clip(n: Int) = ClipboardClip.Text(origin = Workspace.Id(), content = "clip $n")

    private val granted = TestEntitlement.granted()
    private val denied = TestEntitlement.denied()
    private val unresolved = TestEntitlement.unresolved()

    @Test
    fun `the free defaults are remove-on-paste on and three clips`() {
        ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT shouldBe true
        ClipboardSettings.MAX_ITEMS_FREE_DEFAULT shouldBe 3
    }

    @Test
    fun `each decision maps to its rule, stored defaults included`() = runTest {
        settings(removeOnPaste = false).removeOnPasteFor(granted) shouldBe false
        settings(removeOnPaste = false).removeOnPasteFor(denied) shouldBe true
        settings(removeOnPaste = true).removeOnPasteFor(unresolved) shouldBe null

        settings(maxItems = 10).maxItemsFor(granted) shouldBe 10
        settings(maxItems = 10).maxItemsFor(denied) shouldBe 3
        // A stored value equal to the free default is still no decision: nothing may be trimmed on it.
        settings(maxItems = 3).maxItemsFor(unresolved) shouldBe null
    }

    @Test
    fun `a decided free user keeps three clips, held and shown`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 10), denied)

        repeat(5) { s.repo.add(clip(it)) }
        runCurrent()

        s.repo.held.first().entries.size shouldBe 3
        s.repo.state.first().entries.size shouldBe 3
    }

    @Test
    fun `Pro keeps the stored number of clips`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 10), granted)

        repeat(5) { s.repo.add(clip(it)) }
        runCurrent()

        s.repo.held.first().entries.size shouldBe 5
        s.repo.state.first().entries.size shouldBe 5
    }

    @Test
    fun `without a decision nothing is trimmed, even at the stored default size, and only three show`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 3), unresolved)

        repeat(4) { s.repo.add(clip(it)) }
        runCurrent()

        s.repo.held.first().entries.size shouldBe 4
        s.repo.state.first().entries.map { (it as ClipboardClip.Text).content } shouldBe
            listOf("clip 3", "clip 2", "clip 1")
    }

    @Test
    fun `repeated undecided adds keep every clip until the next decided add trims`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 10), unresolved)
        repeat(6) { s.repo.add(clip(it)) }
        runCurrent()
        s.repo.held.first().entries.size shouldBe 6

        // A later free answer hides, it doesn't trim anything on its own.
        s.gate.decision = denied
        s.display.view = denied.view
        runCurrent()
        s.repo.held.first().entries.size shouldBe 6
        s.repo.state.first().entries.size shouldBe 3

        s.repo.add(clip(6))
        s.repo.held.first().entries.map { (it as ClipboardClip.Text).content } shouldBe
            listOf("clip 6", "clip 5", "clip 4")
    }

    @Test
    fun `clips beyond the free size are hidden once Pro ends, and come back with Pro`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 10), granted)
        repeat(5) { s.repo.add(clip(it)) }
        val shown = s.repo.state.stateIn(backgroundScope, SharingStarted.Eagerly, null)

        s.display.view = TestEntitlement.freeView()
        runCurrent()
        shown.value!!.entries.map { (it as ClipboardClip.Text).content } shouldBe listOf("clip 4", "clip 3", "clip 2")
        // Still held, so their files stay protected while hidden.
        s.repo.held.first().entries.size shouldBe 5

        s.display.view = TestEntitlement.proView()
        runCurrent()
        shown.value!!.entries.size shouldBe 5
    }

    @Test
    fun `a view going back to loading hides right away, also for a late subscriber`() = runTest {
        val s = backgroundScope.setup(settings(maxItems = 10), granted)
        repeat(5) { s.repo.add(clip(it)) }
        runCurrent()

        s.display.view = TestEntitlement.loadingView()
        runCurrent()

        val lateSizes = mutableListOf<Int>()
        backgroundScope.launch { s.repo.state.collect { lateSizes += it.entries.size } }
        runCurrent()
        lateSizes shouldBe listOf(3)
    }

    @Test
    fun `a pasted copy is removed while remove-after-paste applies`() = runTest {
        val s = backgroundScope.setup(settings(removeOnPaste = false), denied)
        val clip = clip(0)
        s.repo.add(clip)

        s.repo.consumeAfterPaste(clip)

        s.repo.held.first().entries shouldBe emptyList()
    }

    @Test
    fun `a Pro user's opt-out keeps a pasted copy`() = runTest {
        val s = backgroundScope.setup(settings(removeOnPaste = false), granted)
        val clip = clip(0)
        s.repo.add(clip)

        s.repo.consumeAfterPaste(clip)

        s.repo.held.first().entries shouldBe listOf(clip)
    }

    @Test
    fun `a pasted file copy is removed while remove-after-paste applies`() = runTest {
        val s = backgroundScope.setup(settings(removeOnPaste = true), granted)
        val clip = ClipboardClip.Paths(origin = Workspace.Id(), paths = emptyList(), mode = ClipboardClip.Paths.Mode.COPY)
        s.repo.add(clip)

        s.repo.consumeAfterPaste(clip)

        s.repo.held.first().entries shouldBe emptyList()
    }

    @Test
    fun `without a decision a paste removes nothing, even with remove-after-paste stored on`() = runTest {
        val s = backgroundScope.setup(settings(removeOnPaste = true), unresolved)
        val clip = clip(0)
        s.repo.add(clip)

        s.repo.consumeAfterPaste(clip)

        s.repo.held.first().entries shouldBe listOf(clip)
    }

    @Test
    fun `a cut clip is left for the move that uses it up, whatever the decision`() = runTest {
        for (decision in listOf(granted, denied, unresolved)) {
            val s = backgroundScope.setup(settings(removeOnPaste = true), decision)
            val clip = ClipboardClip.Paths(origin = Workspace.Id(), paths = emptyList(), mode = ClipboardClip.Paths.Mode.CUT)
            s.repo.add(clip)

            s.repo.consumeAfterPaste(clip)
            s.repo.held.first().entries shouldBe listOf(clip)

            // The move happened: its caller removes the clip.
            s.repo.remove(clip.id)
            s.repo.held.first().entries shouldBe emptyList()
        }
    }
}
