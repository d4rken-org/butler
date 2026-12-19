package eu.darken.butler.main.core

import eu.darken.butler.common.theming.ThemeColor
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemePalette
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.common.theming.ThemeStyle
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class AppThemeTest : BaseTest() {

    private val stored = ThemeState(
        mode = ThemeMode.DARK,
        style = ThemeStyle.MATERIAL_YOU,
        color = ThemeColor.CUSTOM,
        suitColor = 0x123456,
        customSeed = 0x654321,
        customPalette = ThemePalette.VIBRANT,
    )

    @Test
    fun `with Pro access the stored theme applies`() {
        effectiveTheme(stored, hasProAccess = true) shouldBe stored
    }

    @Test
    fun `a confirmed free user gets the default theme and suit`() {
        effectiveTheme(stored, hasProAccess = false) shouldBe ThemeState()
    }
}
