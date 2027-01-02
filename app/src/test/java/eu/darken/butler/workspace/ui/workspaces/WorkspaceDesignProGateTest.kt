package eu.darken.butler.workspace.ui.workspaces

import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.common.compose.rendersAsPro
import eu.darken.butler.workspace.core.WorkspaceRemote
import eu.darken.butler.workspace.core.layout.WorkspacePanelMode
import eu.darken.butler.workspace.ui.manager.WorkspaceDesign
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.Source
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest
import testhelpers.entitlement.TestEntitlement

/**
 * A window is recommended one pane here (412dp wide), so a pinned dual split is above the free tier
 * while the single-pane rail is not.
 *
 * Both sides of the gate read the same generous predicate the badge does, so the three states a
 * paying user can be in - settled Pro, still connecting, and a failed entitlement read - all keep
 * the pinned geometry. Only a settled "no purchase" collapses it.
 */
@Config(qualifiers = "w412dp-h915dp-port")
class WorkspaceDesignProGateTest : ComposeTest() {

    private fun info(isPro: Boolean) = TestEntitlement.view(isPro)

    private fun failedInfo() = EntitlementView(
        entitlement = Entitlement.Free(FreeBasis.Unavailable),
        settled = true,
        historyKnown = true,
        source = Source.PLAY,
    )

    private fun state(mode: WorkspacePanelMode) = WorkspacesViewModel.State(
        state = WorkspaceRemote.State(portraitPanelMode = mode, landscapePanelMode = mode),
        focusedWorkspace = null,
        selectedWorkspaces = emptyMap(),
        isUpgraded = false,
    )

    private fun design(mode: WorkspacePanelMode, info: EntitlementView): WorkspaceDesign {
        lateinit var captured: WorkspaceDesign
        composeTestRule.setContent {
            PreviewWrapper {
                captured = rememberWorkspaceDesign(state(mode), isPro = info.rendersAsPro())
            }
        }
        composeTestRule.waitForIdle()
        return captured
    }

    @Test
    fun `a pro user keeps the pinned dual split`() {
        design(WorkspacePanelMode.DUAL_HORIZONTAL, info(isPro = true)).layout shouldBe
            WorkspaceDesign.Layout.DUAL_HORIZONTAL
    }

    @Test
    fun `a free user falls back to what the window is recommended`() {
        design(WorkspacePanelMode.DUAL_HORIZONTAL, info(isPro = false)).layout shouldBe
            WorkspaceDesign.Layout.SINGLE
    }

    /**
     * A pinned geometry is a choice of the adaptive surface, so the downgrade takes panes, not the
     * rail: without this the free user would be switched to classic.
     */
    @Test
    fun `the downgraded window keeps its navigation rail`() {
        design(WorkspacePanelMode.DUAL_HORIZONTAL, info(isPro = false)).hasNavigationRail shouldBe true
    }

    /** A paying user waiting on billing is in grace, which is Pro. */
    @Test
    fun `a still-loading state falls back like a free user`() {
        design(
            WorkspacePanelMode.DUAL_HORIZONTAL,
            TestEntitlement.loadingView(),
        ).layout shouldNotBe WorkspaceDesign.Layout.DUAL_HORIZONTAL
    }

    @Test
    fun `a failed state reported as not Pro falls back like a free user`() {
        design(
            WorkspacePanelMode.DUAL_HORIZONTAL,
            failedInfo(),
        ).layout shouldNotBe WorkspaceDesign.Layout.DUAL_HORIZONTAL
    }

    @Test
    fun `a free user keeps a single-pane rail, which is what this window is recommended`() {
        val design = design(WorkspacePanelMode.SINGLE_RAIL, info(isPro = false))

        design.layout shouldBe WorkspaceDesign.Layout.SINGLE
        design.hasNavigationRail shouldBe true
    }

    @Test
    fun `the classic surface stays rail-less for a free user`() {
        val design = design(WorkspacePanelMode.SINGLE, info(isPro = false))

        design.layout shouldBe WorkspaceDesign.Layout.SINGLE
        design.hasNavigationRail shouldBe false
    }
}
