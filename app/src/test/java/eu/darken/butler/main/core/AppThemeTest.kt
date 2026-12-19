package eu.darken.butler.main.core

import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.common.theming.ThemeColor
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemePalette
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.common.theming.ThemeStyle
import eu.darken.butler.upgrade.UpgradeRepo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    private fun <T> value(stored: T): DataStoreValue<T> = mockk { every { flow } returns MutableStateFlow(stored) }

    private val generalSettings = mockk<GeneralSettings> {
        every { themeMode } returns value(stored.mode)
        every { themeStyle } returns value(stored.style)
        every { themeColor } returns value(stored.color)
        every { mascotSuitColor } returns value(stored.suitColor)
        every { themeCustomSeed } returns value(stored.customSeed)
        every { themeCustomPalette } returns value(stored.customPalette)
    }

    private fun info(pro: Boolean, confirmedNotPro: Boolean): UpgradeRepo.Info = mockk {
        every { isPro } returns pro
        every { isConfirmedNotPro } returns confirmedNotPro
    }

    @Test
    fun `the stored theme shows until a lookup confirms a free user, and returns with Pro`() = runTest {
        val upgradeInfo = MutableSharedFlow<UpgradeRepo.Info>(replay = 1)
        val upgradeRepo = mockk<UpgradeRepo> { every { this@mockk.upgradeInfo } returns upgradeInfo }
        val appTheme = AppTheme(backgroundScope, generalSettings, upgradeRepo)

        runCurrent()
        appTheme.current shouldBe stored

        upgradeInfo.emit(info(pro = false, confirmedNotPro = false))
        runCurrent()
        appTheme.current shouldBe stored

        upgradeInfo.emit(info(pro = false, confirmedNotPro = true))
        runCurrent()
        appTheme.current shouldBe ThemeState()

        upgradeInfo.emit(info(pro = true, confirmedNotPro = false))
        runCurrent()
        appTheme.current shouldBe stored
    }
}
