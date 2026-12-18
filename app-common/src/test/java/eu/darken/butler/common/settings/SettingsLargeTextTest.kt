package eu.darken.butler.common.settings

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.PreviewWrapper
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import testhelpers.ComposeTest
import kotlin.math.absoluteValue

@Config(qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLargeTextTest : ComposeTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val badgeDescription = context.getString(
        R.string.common_requires_upgrade_description,
        context.getString(R.string.common_upgrade_badge_label),
    )

    @Test
    fun `at double text size a long gated title wraps in full next to the star`() {
        composeTestRule.setContent {
            PreviewWrapper {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = true,
                        onCheckedChange = {},
                        onUpgrade = {},
                    )
                }
            }
        }

        val title = titleLayout()
        title.lineCount shouldBeGreaterThan 2
        title.hasVisualOverflow shouldBe false
        title.isLineEllipsized(title.lineCount - 1) shouldBe false

        val badge = composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        (badge.width - badge.height).value.absoluteValue shouldBeLessThan 1f

        // Star, icon and switch sit on the title's first line, not in the middle of the wrapped block.
        val firstLine = firstTitleLineCenter()
        centerOf(composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true)) shouldBeCloseTo firstLine
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_ICON_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_TRAILING_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
    }

    @Test
    fun `a row that loses a large badge still centers on the first title line`() {
        // At 2x the star's half height is 18dp; at 1x the title's first line centers at 12dp. A stale
        // badge height would push the title line 6dp below the icon and the switch.
        var locked by mutableStateOf(true)
        var fontScale by mutableStateOf(2f)
        composeTestRule.setContent {
            PreviewWrapper {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = false,
                        onCheckedChange = {},
                        onUpgrade = if (locked) ({}) else null,
                    )
                }
            }
        }
        composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true).assertExists()

        locked = false
        fontScale = 1f
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true).assertDoesNotExist()
        val firstLine = firstTitleLineCenter()
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_ICON_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_TRAILING_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
    }

    @Test
    fun `the chip sits on the first line of a wrapped title`() {
        composeTestRule.setContent {
            PreviewWrapper {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.Settings,
                        title = TITLE,
                        subtitle = SUBTITLE,
                        checked = false,
                        onCheckedChange = {},
                        onUpgrade = {},
                    )
                }
            }
        }

        titleLayout().lineCount shouldBeGreaterThan 1
        val chip = composeTestRule.onNodeWithText(badgeDescription, useUnmergedTree = true)
        val chipBounds = chip.getUnclippedBoundsInRoot()
        chipBounds.width.value shouldBeGreaterThan chipBounds.height.value
        val firstLine = firstTitleLineCenter()
        centerOf(chip) shouldBeCloseTo firstLine
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_ICON_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
        centerOf(composeTestRule.onNodeWithTag(SETTINGS_ITEM_TRAILING_TAG, useUnmergedTree = true)) shouldBeCloseTo firstLine
    }

    private fun firstTitleLineCenter(): Dp {
        val title = titleLayout()
        val titleTop = composeTestRule.onNodeWithText(TITLE, useUnmergedTree = true).getUnclippedBoundsInRoot().top
        return titleTop + with(composeTestRule.density) { ((title.getLineTop(0) + title.getLineBottom(0)) / 2).toDp() }
    }

    private fun centerOf(node: SemanticsNodeInteraction): Dp {
        val bounds = node.getUnclippedBoundsInRoot()
        return (bounds.top + bounds.bottom) / 2
    }

    // Badge and title line centers both round to whole pixels, so allow just over 1dp at mdpi.
    private infix fun Dp.shouldBeCloseTo(expected: Dp) {
        (this - expected).value.absoluteValue shouldBeLessThan 1.5f
    }

    private fun titleLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeTestRule.onNodeWithText(TITLE, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!
            .invoke(results)
        return results.single()
    }

    companion object {
        private const val TITLE = "Vor dem Verschieben in den Papierkorb fragen"
        private const val SUBTITLE = "Fragt nach, bevor Dateien in den Papierkorb verschoben werden."
    }
}
