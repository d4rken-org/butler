package eu.darken.butler.common.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Notifications
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import eu.darken.butler.common.compose.PreviewWrapper
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelpers.ComposeTest

@Config(qualifiers = "w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsSwitchItemTest : ComposeTest() {

    private val changes = mutableListOf<Boolean>()

    private fun setContent(checked: Boolean, enabled: Boolean = true) {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Notifications,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = checked,
                    onCheckedChange = { changes += it },
                    enabled = enabled,
                )
            }
        }
    }

    @Test
    fun `tapping an off row turns it on once`() {
        setContent(checked = false)

        composeTestRule.onNode(isToggleable()).assertIsOff().performClick()

        composeTestRule.runOnIdle {
            changes shouldBe listOf(true)
        }
    }

    @Test
    fun `tapping an on row turns it off once`() {
        setContent(checked = true)

        composeTestRule.onNode(isToggleable()).assertIsOn().performClick()

        composeTestRule.runOnIdle {
            changes shouldBe listOf(false)
        }
    }

    @Test
    fun `the whole row is the single switch target`() {
        setContent(checked = true)

        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(1)

        val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        val row = isToggleable() and switchRole and hasText(TITLE) and hasText(SUBTITLE)
        composeTestRule.onNode(row).assertExists()
    }

    @Test
    fun `a disabled row ignores taps`() {
        setContent(checked = false, enabled = false)

        composeTestRule.onNode(isToggleable())
            .assertIsNotEnabled()
            .performTouchInput { click() }

        composeTestRule.runOnIdle {
            changes.shouldBeEmpty()
        }
    }

    @Test
    fun `the switch fits the title line`() {
        composeTestRule.setContent {
            PreviewWrapper {
                Column {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Notifications,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = true,
                        onCheckedChange = {},
                    )
                    SettingsPreferenceItem(
                        icon = Icons.TwoTone.Notifications,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        onClick = {},
                    )
                }
            }
        }

        val switchRow = composeTestRule.onNode(isToggleable()).getUnclippedBoundsInRoot()
        val plainRow = composeTestRule.onNode(hasClickAction() and !isToggleable()).getUnclippedBoundsInRoot()

        (switchRow.bottom - switchRow.top) shouldBe (plainRow.bottom - plainRow.top)
    }

    companion object {
        private const val TITLE = "Extra notification"
        private const val SUBTITLE = "Shows a second notification"
    }
}
