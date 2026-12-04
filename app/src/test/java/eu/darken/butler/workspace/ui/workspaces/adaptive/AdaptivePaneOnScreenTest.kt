package eu.darken.butler.workspace.ui.workspaces.adaptive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.darken.butler.common.ca.toCaString
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.workspace.core.Workspace
import eu.darken.butler.workspace.ui.LocalWorkspacePageHosts
import eu.darken.butler.workspace.ui.LocalWorkspacePageOnScreen
import eu.darken.butler.workspace.ui.WorkspacePageHostEntry
import eu.darken.butler.workspace.ui.manager.WorkspaceDesign
import eu.darken.butler.workspace.ui.workspaces.AdaptiveWorkspaceLayout
import eu.darken.butler.workspace.ui.workspaces.asPaneInfo
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelpers.ComposeTest

class AdaptivePaneOnScreenTest : ComposeTest() {

    private val tabA = tab("A")
    private val tabB = tab("B")

    private class RecordingHost : WorkspacePageHostEntry {
        val onScreen = mutableMapOf<Workspace.Id, Boolean>()

        @Composable
        override fun Content(id: Workspace.Id, design: WorkspaceDesign) {
            onScreen[id] = LocalWorkspacePageOnScreen.current
        }

        @Composable
        override fun Overlays(id: Workspace.Id, design: WorkspaceDesign) = Unit
    }

    @Test
    fun `every pane occupant is on screen until a full-screen modal covers them`() {
        val host = RecordingHost()
        var fullScreenModalVisible by mutableStateOf(false)

        composeTestRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(
                    LocalWorkspacePageHosts provides mapOf(Workspace.Type.EXPLORER to host),
                ) {
                    AdaptiveWorkspaceLayout(
                        design = WorkspaceDesign(layout = WorkspaceDesign.Layout.DUAL_VERTICAL),
                        workspaces = listOf(tabA, tabB),
                        selected = mapOf(0 to tabA.asPaneInfo(), 1 to tabB.asPaneInfo()),
                        focusedId = tabA.id,
                        focusedRootId = tabA.id,
                        dividerPositions = DividerPositions(),
                        onDividerPositionsChange = {},
                        showPaneNumbers = false,
                        showPaneOverlay = false,
                        onPaneMenuToggle = {},
                        onScreenAction = {},
                        managerDialogStates = emptyMap(),
                        bannerStates = emptyMap(),
                        onDismissBanner = {},
                        clickToFocus = true,
                        fullScreenModalVisible = fullScreenModalVisible,
                        onShareError = { _, _ -> },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // The unfocused pane is still visible, so it counts as on screen too.
        host.onScreen shouldBe mapOf(tabA.id to true, tabB.id to true)

        composeTestRule.runOnIdle { fullScreenModalVisible = true }
        composeTestRule.waitForIdle()

        host.onScreen shouldBe mapOf(tabA.id to false, tabB.id to false)
    }

    companion object {
        private fun tab(name: String) = Workspace.Info(
            id = Workspace.Id(),
            type = Workspace.Type.EXPLORER,
            title = name.toCaString(),
            lifecycleState = Workspace.LifecycleState.Ready,
        )
    }
}
