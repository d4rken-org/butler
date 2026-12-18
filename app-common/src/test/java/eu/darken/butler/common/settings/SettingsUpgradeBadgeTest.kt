package eu.darken.butler.common.settings

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.PreviewWrapper
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest

@Config(qualifiers = "w400dp-h800dp")
class SettingsUpgradeBadgeTest : ComposeTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val badgeLabel = context.getString(R.string.common_upgrade_badge_label)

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

        composeTestRule.onNodeWithText(badgeLabel).assertDoesNotExist()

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

        composeTestRule.onNodeWithText(badgeLabel).assertIsDisplayed()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        clicks shouldBe 0
    }

    @Test
    fun `a gated switch row has no toggle left to hit`() {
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

        // A gated row is a plain clickable, not a switch: no toggleable node exists, and a tap routes
        // to the upgrade.
        composeTestRule.onNode(isToggleable()).assertDoesNotExist()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        toggles shouldBe 0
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

        composeTestRule.onNodeWithText(badgeLabel).assertDoesNotExist()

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

        composeTestRule.onNodeWithText(badgeLabel).assertDoesNotExist()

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

        composeTestRule.onNodeWithText(badgeLabel).assertDoesNotExist()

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

    @Test
    fun `just below large text the badge keeps its label`() {
        renderGatedAtFontScale(1.49f)

        composeTestRule.onNodeWithText(badgeLabel, useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithContentDescription(badgeLabel, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `at large text the badge is only the star and still announces the label`() {
        renderGatedAtFontScale(1.5f)

        composeTestRule.onNodeWithText(badgeLabel, useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription(badgeLabel, useUnmergedTree = true).assertExists()
        composeTestRule.onNode(hasText(TITLE) and hasContentDescription(badgeLabel)).assertExists()

        composeTestRule.onNodeWithText(TITLE).performClick()
        upgrades shouldBe 1
        clicks shouldBe 0
    }

    companion object {
        private const val TITLE = "Row title"
        private const val SUBTITLE = "Row subtitle"
    }
}
