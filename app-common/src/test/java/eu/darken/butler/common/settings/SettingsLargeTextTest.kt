package eu.darken.butler.common.settings

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.PreviewWrapper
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

        // The star sits on the title's first line, not in the middle of the wrapped block.
        val titleBounds = composeTestRule.onNodeWithText(TITLE, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val firstLineCenter = with(composeTestRule.density) {
            ((title.getLineTop(0) + title.getLineBottom(0)) / 2).toDp()
        }
        val badgeCenter = (badge.top + badge.bottom) / 2
        (badgeCenter - (titleBounds.top + firstLineCenter)).value.absoluteValue shouldBeLessThan 1f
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
