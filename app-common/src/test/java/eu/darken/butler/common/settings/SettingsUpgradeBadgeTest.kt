package eu.darken.butler.common.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.PreviewWrapper
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelpers.ComposeTest
import kotlin.math.absoluteValue

@Config(qualifiers = "w400dp-h800dp")
class SettingsUpgradeBadgeTest : ComposeTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val badgeDescription = context.getString(
        R.string.common_requires_upgrade_description,
        context.getString(R.string.common_upgrade_badge_label),
    )

    private var clicks = 0
    private var upgrades = 0
    private var toggles = 0

    @Test
    fun `an ungated preference row has no badge and runs its own action`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsPreferenceItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    onClick = { clicks++ },
                )
            }
        }

        composeTestRule.onNodeWithText(badgeDescription).assertDoesNotExist()

        composeTestRule.onNodeWithText(TITLE).performClick()
        clicks shouldBe 1
        upgrades shouldBe 0
    }

    @Test
    fun `a gated preference row shows the badge and routes to the upgrade`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsPreferenceItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    onClick = { clicks++ },
                    onUpgrade = { upgrades++ },
                )
            }
        }

        composeTestRule.onNodeWithText(badgeDescription).assertIsDisplayed()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        clicks shouldBe 0
    }

    @Test
    fun `a gated switch row is an upgrade button, not a switch`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = false,
                    onCheckedChange = { toggles++ },
                    onUpgrade = { upgrades++ },
                )
            }
        }

        composeTestRule.onNode(isToggleable()).assertDoesNotExist()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeTestRule.onNode(button and hasText(TITLE) and hasText(badgeDescription)).assertExists()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        toggles shouldBe 0
    }

    @Test
    fun `a gated switch row that is on is still only an upgrade button`() {
        val changes = mutableListOf<Boolean>()
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = true,
                    onCheckedChange = { changes += it },
                    onUpgrade = { upgrades++ },
                )
            }
        }

        composeTestRule.onNode(isToggleable()).assertDoesNotExist()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeTestRule.onNode(button and hasText(TITLE)).performClick()
        upgrades shouldBe 1
        changes.shouldBeEmpty()
    }

    @Test
    fun `a locked switch row announces the state it shows`() {
        composeTestRule.setContent {
            PreviewWrapper {
                Column {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = true,
                        onCheckedChange = {},
                        onUpgrade = {},
                    )
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE2,
                        subtitle = SUBTITLE,
                        checked = false,
                        onCheckedChange = {},
                        onUpgrade = {},
                    )
                }
            }
        }

        fun stateOf(title: String) = composeTestRule.onNode(hasText(title) and hasText(badgeDescription))
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

        stateOf(TITLE) shouldBe context.getString(R.string.common_state_on)
        stateOf(TITLE2) shouldBe context.getString(R.string.common_state_off)
    }

    @Test
    fun `an unlocked switch row leaves its state to the toggle`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = true,
                    onCheckedChange = {},
                )
            }
        }

        composeTestRule.onNode(isToggleable()).fetchSemanticsNode().config
            .contains(SemanticsProperties.StateDescription) shouldBe false
    }

    @Test
    fun `a locked row reads title, badge, description in order`() {
        composeTestRule.setContent {
            PreviewWrapper {
                Column {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = false,
                        onCheckedChange = {},
                        onUpgrade = {},
                    )
                    SettingsPreferenceItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE2,
                        subtitle = SUBTITLE,
                        onClick = {},
                        onUpgrade = {},
                    )
                }
            }
        }

        fun spokenTexts(title: String) = composeTestRule.onNode(hasText(title) and hasText(badgeDescription))
            .fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }

        spokenTexts(TITLE) shouldBe listOf(TITLE, badgeDescription, SUBTITLE)
        spokenTexts(TITLE2) shouldBe listOf(TITLE2, badgeDescription, SUBTITLE)
    }

    @Test
    fun `an ungated switch row keeps its toggle`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = false,
                    onCheckedChange = { toggles++ },
                )
            }
        }

        composeTestRule.onNodeWithText(badgeDescription).assertDoesNotExist()

        composeTestRule.onNode(isToggleable()).assertIsEnabled()
        composeTestRule.onNode(isToggleable()).performClick()
        toggles shouldBe 1
    }

    @Test
    fun `a disabled preference row drops the badge and the upgrade route`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsPreferenceItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    enabled = false,
                    onClick = { clicks++ },
                    onUpgrade = { upgrades++ },
                )
            }
        }

        composeTestRule.onNodeWithText(badgeDescription).assertDoesNotExist()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 0
        clicks shouldBe 0
    }

    @Test
    fun `a disabled switch row drops the badge and the upgrade route`() {
        composeTestRule.setContent {
            PreviewWrapper {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Settings,
                    title = TITLE,
                    subtitle = SUBTITLE,
                    checked = false,
                    enabled = false,
                    onCheckedChange = { toggles++ },
                    onUpgrade = { upgrades++ },
                )
            }
        }

        composeTestRule.onNodeWithText(badgeDescription).assertDoesNotExist()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 0
        toggles shouldBe 0
    }

    private fun renderGatedAtFontScale(fontScale: Float) {
        composeTestRule.setContent {
            PreviewWrapper {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    SettingsPreferenceItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        onClick = { clicks++ },
                        onUpgrade = { upgrades++ },
                    )
                }
            }
        }
    }

    private fun badgeBounds() =
        composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `just below large text the badge is a chip`() {
        renderGatedAtFontScale(1.49f)

        val badge = badgeBounds()
        badge.width shouldBeGreaterThan badge.height * 1.5f
        composeTestRule.onNode(hasText(TITLE) and hasText(badgeDescription)).assertExists()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `at large text the badge is only the star and announces the same`() {
        renderGatedAtFontScale(1.5f)

        val badge = badgeBounds()
        (badge.width - badge.height).value.absoluteValue shouldBeLessThan 1f
        composeTestRule.onNode(hasText(TITLE) and hasText(badgeDescription)).assertExists()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        clicks shouldBe 0
    }

    companion object {
        private const val TITLE = "Row title"
        private const val TITLE2 = "Second row title"
        private const val SUBTITLE = "Row subtitle"
    }
}
