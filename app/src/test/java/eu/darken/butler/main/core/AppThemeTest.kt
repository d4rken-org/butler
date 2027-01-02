package eu.darken.butler.main.core

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.common.theming.ThemeColor
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemePalette
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.common.theming.ThemeStyle
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement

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
        effectiveTheme(stored, isPro = true) shouldBe stored
    }

    @Test
    fun `a confirmed free user gets the default theme and suit`() {
        effectiveTheme(stored, isPro = false) shouldBe ThemeState()
    }

    private fun <T> value(stored: T): DataStoreValue<T> = mockk { every { flow } returns MutableStateFlow(stored) }

    private val generalSettings = mockk<GeneralSettings> {
        every { themeMode } returns value(stored.mode)
        every { themeStyle } returns value(stored.style)
        every { themeColor } returns value(stored.color)
        every { mascotSuitColor } returns value(stored.suitColor)
        every { themeCustomSeed } returns value(stored.customSeed)
        every { themeCustomPalette } returns value(stored.customPalette)
    }

    @Test
    fun `an owner's first activity already gets the stored theme`() = runTest {
        val proDisplay = TestEntitlement.display(pro = true)

        AppTheme(backgroundScope, generalSettings, proDisplay).current shouldBe stored
    }

    @Test
    fun `without an answer the app starts free, then follows Pro`() = runTest {
        val proDisplay = TestEntitlement.display(TestEntitlement.loadingView())
        val appTheme = AppTheme(backgroundScope, generalSettings, proDisplay)

        appTheme.current shouldBe ThemeState()

        proDisplay.view = TestEntitlement.proView()
        runCurrent()
        appTheme.current shouldBe stored

        proDisplay.view = TestEntitlement.freeView()
        runCurrent()
        appTheme.current shouldBe ThemeState()
    }
}
