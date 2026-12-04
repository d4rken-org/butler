package eu.darken.butler.workspace.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelpers.ComposeTest

class WorkspacePageShownEffectTest : ComposeTest() {

    private val events = mutableListOf<String>()
    private val onScreen = mutableStateOf(true)
    private val present = mutableStateOf(true)

    private fun setEffect(owner: TestLifecycleOwner) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides owner,
                LocalWorkspacePageOnScreen provides onScreen.value,
            ) {
                if (present.value) {
                    WorkspacePageShownEffect(
                        onShown = { events += "shown" },
                        onHidden = { events += "hidden" },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun TestLifecycleOwner.moveTo(state: Lifecycle.State) {
        composeTestRule.runOnIdle { registry.currentState = state }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `shown once on first composition when resumed and on screen`() {
        setEffect(TestLifecycleOwner(Lifecycle.State.RESUMED))

        events shouldBe listOf("shown")
    }

    @Test
    fun `dropping below resumed hides and resuming shows again`() {
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        setEffect(owner)

        owner.moveTo(Lifecycle.State.STARTED)
        events shouldBe listOf("shown", "hidden")

        owner.moveTo(Lifecycle.State.RESUMED)
        events shouldBe listOf("shown", "hidden", "shown")
    }

    @Test
    fun `going off screen hides and coming back shows again`() {
        setEffect(TestLifecycleOwner(Lifecycle.State.RESUMED))

        onScreen.value = false
        composeTestRule.waitForIdle()
        events shouldBe listOf("shown", "hidden")

        onScreen.value = true
        composeTestRule.waitForIdle()
        events shouldBe listOf("shown", "hidden", "shown")
    }

    @Test
    fun `leaving composition hides`() {
        setEffect(TestLifecycleOwner(Lifecycle.State.RESUMED))

        present.value = false
        composeTestRule.waitForIdle()

        events shouldBe listOf("shown", "hidden")
    }

    @Test
    fun `nothing fires until the lifecycle reaches resumed`() {
        val owner = TestLifecycleOwner(Lifecycle.State.STARTED)
        setEffect(owner)

        events shouldBe emptyList()

        owner.moveTo(Lifecycle.State.RESUMED)
        events shouldBe listOf("shown")
    }

    private class TestLifecycleOwner(initial: Lifecycle.State) : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this).apply {
            currentState = initial
        }
        override val lifecycle: Lifecycle get() = registry
    }
}
