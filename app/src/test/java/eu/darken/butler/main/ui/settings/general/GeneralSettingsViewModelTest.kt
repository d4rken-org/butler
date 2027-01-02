package eu.darken.butler.main.ui.settings.general

import eu.darken.butler.common.compose.tour.GuidedTourController
import eu.darken.butler.common.datastore.DataStoreValue
import eu.darken.butler.common.files.mediastore.MediaIndexSettings
import eu.darken.butler.common.locale.LocaleManager
import eu.darken.butler.common.theming.ThemeColor
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemePalette
import eu.darken.butler.common.theming.ThemeStyle
import eu.darken.butler.main.core.GeneralSettings
import eu.darken.butler.main.core.motd.MotdSettings
import eu.darken.butler.provider.documents.core.DocumentsProviderSettings
import eu.darken.entitlement.ProDisplay
import eu.darken.entitlement.ProGate
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider
import testhelpers.entitlement.TestEntitlement

/**
 * The screen state is combined from a row of booleans, so a positional slip compiles cleanly and
 * silently shows or writes the wrong preference.
 */
class GeneralSettingsViewModelTest : BaseTest() {

    private lateinit var updateCheckEnabled: MutableStateFlow<Boolean>
    private lateinit var confirmExitEnabled: MutableStateFlow<Boolean>
    private lateinit var displayCutoutAvoided: MutableStateFlow<Boolean>
    private lateinit var motdEnabled: MutableStateFlow<Boolean>
    private lateinit var documentsProviderEnabled: MutableStateFlow<Boolean>
    private lateinit var mediaIndexEnabled: MutableStateFlow<Boolean>

    private lateinit var suitColor: MutableStateFlow<Int?>

    private lateinit var suitColorValue: DataStoreValue<Int?>
    private lateinit var customSeedValue: DataStoreValue<Int?>
    private lateinit var customPaletteValue: DataStoreValue<ThemePalette>
    private lateinit var updateCheckValue: DataStoreValue<Boolean>
    private lateinit var confirmExitValue: DataStoreValue<Boolean>
    private lateinit var displayCutoutValue: DataStoreValue<Boolean>
    private lateinit var motdValue: DataStoreValue<Boolean>
    private lateinit var documentsProviderValue: DataStoreValue<Boolean>
    private lateinit var mediaIndexValue: DataStoreValue<Boolean>

    private lateinit var generalSettings: GeneralSettings
    private lateinit var motdSettings: MotdSettings
    private lateinit var documentsProviderSettings: DocumentsProviderSettings
    private lateinit var mediaIndexSettings: MediaIndexSettings

    private val localeManager: LocaleManager = mockk(relaxed = true)
    private val guidedTourController: GuidedTourController = mockk(relaxed = true)
    private lateinit var proDisplay: ProDisplay
    private lateinit var proGate: ProGate

    private lateinit var themeModeValue: DataStoreValue<ThemeMode>
    private lateinit var themeStyleValue: DataStoreValue<ThemeStyle>
    private lateinit var themeColorValue: DataStoreValue<ThemeColor>

    /** [pro] null is no answer yet: the display is loading and a decision is unresolved. */
    private fun setPro(pro: Boolean?) {
        proDisplay = TestEntitlement.display(
            if (pro == null) TestEntitlement.loadingView() else TestEntitlement.view(pro),
        )
        proGate = TestEntitlement.gate(
            if (pro == null) TestEntitlement.unresolved() else TestEntitlement.decision(pro),
        )
    }

    private fun <T> writable(stored: T): DataStoreValue<T> = mockk {
        every { flow } returns MutableStateFlow(stored)
        coEvery { update(any()) } returns DataStoreValue.Updated(old = stored, new = stored)
    }

    @BeforeEach
    fun setup() {
        setPro(false)

        updateCheckEnabled = MutableStateFlow(true)
        confirmExitEnabled = MutableStateFlow(true)
        displayCutoutAvoided = MutableStateFlow(true)
        motdEnabled = MutableStateFlow(true)
        documentsProviderEnabled = MutableStateFlow(true)
        mediaIndexEnabled = MutableStateFlow(true)
        suitColor = MutableStateFlow(null)

        suitColorValue = mockk {
            every { flow } returns suitColor
            coEvery { update(any()) } returns DataStoreValue.Updated(old = null, new = null)
        }
        customSeedValue = mockk {
            every { flow } returns MutableStateFlow<Int?>(null)
            coEvery { update(any()) } returns DataStoreValue.Updated(old = null, new = null)
        }
        customPaletteValue = mockk {
            every { flow } returns MutableStateFlow(ThemePalette.TONAL_SPOT)
            coEvery { update(any()) } returns DataStoreValue.Updated(
                old = ThemePalette.TONAL_SPOT,
                new = ThemePalette.TONAL_SPOT,
            )
        }
        updateCheckValue = booleanValue(updateCheckEnabled)
        confirmExitValue = booleanValue(confirmExitEnabled)
        displayCutoutValue = booleanValue(displayCutoutAvoided)
        motdValue = booleanValue(motdEnabled)
        documentsProviderValue = booleanValue(documentsProviderEnabled)
        mediaIndexValue = booleanValue(mediaIndexEnabled)

        themeModeValue = writable(ThemeMode.DARK)
        themeStyleValue = writable(ThemeStyle.DEFAULT)
        themeColorValue = writable(ThemeColor.GREEN)

        generalSettings = mockk {
            every { themeMode } returns themeModeValue
            every { themeStyle } returns themeStyleValue
            every { themeColor } returns themeColorValue
            every { mascotSuitColor } returns suitColorValue
            every { themeCustomSeed } returns customSeedValue
            every { themeCustomPalette } returns customPaletteValue
            every { isUpdateCheckEnabled } returns updateCheckValue
            every { isConfirmExitEnabled } returns confirmExitValue
            every { isDisplayCutoutAvoided } returns displayCutoutValue
        }
        motdSettings = mockk { every { isMotdEnabled } returns motdValue }
        documentsProviderSettings = mockk { every { isEnabled } returns documentsProviderValue }
        mediaIndexSettings = mockk { every { isEnabled } returns mediaIndexValue }
    }

    private fun booleanValue(source: MutableStateFlow<Boolean>): DataStoreValue<Boolean> = mockk {
        every { flow } returns source
        coEvery { update(any()) } returns DataStoreValue.Updated(old = true, new = false)
    }

    private fun createViewModel() = GeneralSettingsViewModel(
        dispatcherProvider = TestDispatcherProvider(),
        generalSettings = generalSettings,
        guidedTourController = guidedTourController,
        localeManager = localeManager,
        motdSettings = motdSettings,
        documentsProviderSettings = documentsProviderSettings,
        mediaIndexSettings = mediaIndexSettings,
        proDisplay = proDisplay,
        proGate = proGate,
    )

    @Test
    fun `avoidDisplayCutout reflects the stored preference`() = runTest {
        displayCutoutAvoided.value = true
        createViewModel().state.filterNotNull().first().avoidDisplayCutout shouldBe true

        displayCutoutAvoided.value = false
        createViewModel().state.filterNotNull().first().let {
            it.avoidDisplayCutout shouldBe false
            // ...without dragging the neighboring switches along
            it.confirmExitEnabled shouldBe true
            it.updateCheckEnabled shouldBe true
        }
    }

    @Test
    fun `State defaults the switch to off`() {
        GeneralSettingsViewModel.State().avoidDisplayCutout shouldBe false
    }

    @Test
    fun `updateThemeCustom writes the seed and the palette`() = runTest {
        setPro(true)
        createViewModel().updateThemeCustom(0x1565C0, ThemePalette.MONOCHROME)

        val seed = slot<(Int?) -> Int?>()
        coVerify { customSeedValue.update(capture(seed)) }
        seed.captured(null) shouldBe 0x1565C0

        val palette = slot<(ThemePalette) -> ThemePalette?>()
        coVerify { customPaletteValue.update(capture(palette)) }
        palette.captured(ThemePalette.TONAL_SPOT) shouldBe ThemePalette.MONOCHROME

        coVerify(exactly = 0) { suitColorValue.update(any()) }
    }

    private fun GeneralSettingsViewModel.changeEveryThemeSetting() {
        updateThemeMode(ThemeMode.LIGHT)
        updateThemeStyle(ThemeStyle.MATERIAL_YOU)
        updateThemeColor(ThemeColor.CUSTOM)
        updateThemeCustom(0x1565C0, ThemePalette.MONOCHROME)
        onSuitColorSelected(0x123456)
    }

    @Test
    fun `without Pro theme changes leave every stored theme value alone`() = runTest {
        createViewModel().changeEveryThemeSetting()

        coVerify(exactly = 0) { themeModeValue.update(any()) }
        coVerify(exactly = 0) { themeStyleValue.update(any()) }
        coVerify(exactly = 0) { themeColorValue.update(any()) }
        coVerify(exactly = 0) { customSeedValue.update(any()) }
        coVerify(exactly = 0) { customPaletteValue.update(any()) }
        coVerify(exactly = 0) { suitColorValue.update(any()) }
    }

    @Test
    fun `a Pro user's theme changes are all saved`() = runTest {
        setPro(true)
        createViewModel().changeEveryThemeSetting()

        coVerify(exactly = 1) { themeModeValue.update(any()) }
        coVerify(exactly = 1) { themeStyleValue.update(any()) }
        coVerify(exactly = 1) { themeColorValue.update(any()) }
        coVerify(exactly = 1) { customSeedValue.update(any()) }
        coVerify(exactly = 1) { customPaletteValue.update(any()) }
        coVerify(exactly = 1) { suitColorValue.update(any()) }
    }

    @Test
    fun `without Pro the screen shows the theme the app uses, not the stored one`() = runTest {
        createViewModel().state.filterNotNull().first().themeState.mode shouldBe ThemeMode.SYSTEM

        setPro(true)
        createViewModel().state.filterNotNull().first().themeState.mode shouldBe ThemeMode.DARK
    }

    @Test
    fun `updateAvoidDisplayCutout writes only the cutout preference`() = runTest {
        createViewModel().updateAvoidDisplayCutout(false)

        val written = slot<(Boolean) -> Boolean?>()
        coVerify { displayCutoutValue.update(capture(written)) }
        written.captured(true) shouldBe false

        coVerify(exactly = 0) { confirmExitValue.update(any()) }
        coVerify(exactly = 0) { updateCheckValue.update(any()) }
        coVerify(exactly = 0) { motdValue.update(any()) }
        coVerify(exactly = 0) { documentsProviderValue.update(any()) }
        coVerify(exactly = 0) { mediaIndexValue.update(any()) }
        coVerify(exactly = 0) { customSeedValue.update(any()) }
        coVerify(exactly = 0) { customPaletteValue.update(any()) }
    }

    @Test
    fun `isMediaIndexEnabled reflects the stored preference`() = runTest {
        mediaIndexEnabled.value = false
        createViewModel().state.filterNotNull().first().let {
            it.isMediaIndexEnabled shouldBe false
            it.isDocumentsProviderEnabled shouldBe true
        }
    }

    @Test
    fun `State defaults the media index switch to on`() {
        GeneralSettingsViewModel.State().isMediaIndexEnabled shouldBe true
    }

    @Test
    fun `updateMediaIndexEnabled writes only the media index preference`() = runTest {
        createViewModel().updateMediaIndexEnabled(false)

        val written = slot<(Boolean) -> Boolean?>()
        coVerify { mediaIndexValue.update(capture(written)) }
        written.captured(true) shouldBe false

        coVerify(exactly = 0) { documentsProviderValue.update(any()) }
        coVerify(exactly = 0) { displayCutoutValue.update(any()) }
    }
}
