package eu.darken.butler.common.compose

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import eu.darken.butler.common.R
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemeState
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest

/** The app's theme setting and the system's night mode can disagree; the static mascot follows the app. */
class MascotStaticThemeTest : ComposeTest() {

    private fun staticFills(mode: ThemeMode): List<Int> {
        var vector: ImageVector? = null
        composeTestRule.setContent {
            PreviewWrapper(theme = ThemeState(mode = mode)) {
                vector = mascotVector(R.drawable.mascot_normal, hat = null)
            }
        }
        composeTestRule.waitForIdle()
        return vector!!.root.mapNotNull { ((it as? VectorPath)?.fill as? SolidColor)?.value?.toArgb()?.and(0xFFFFFF) }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `a dark app theme on a light system wears the night suit`() {
        val fills = staticFills(ThemeMode.DARK)
        fills shouldContain NIGHT_SUIT
        fills shouldNotContain DAY_SUIT
    }

    @Test
    @Config(qualifiers = "night")
    fun `a light app theme on a dark system wears the day suit`() {
        val fills = staticFills(ThemeMode.LIGHT)
        fills shouldContain DAY_SUIT
        fills shouldNotContain NIGHT_SUIT
    }

    companion object {
        private const val DAY_SUIT = 0x262626
        private const val NIGHT_SUIT = 0x3d4a63
    }
}
