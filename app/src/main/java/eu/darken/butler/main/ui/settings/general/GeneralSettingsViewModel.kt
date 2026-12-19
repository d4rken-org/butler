package eu.darken.butler.main.ui.settings.general

import android.annotation.SuppressLint
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.butler.common.compose.tour.GuidedTourController
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.mediastore.MediaIndexSettings
import eu.darken.butler.common.flow.combine
import eu.darken.butler.common.hasApiLevel
import eu.darken.butler.common.locale.LocaleManager
import eu.darken.butler.common.navigation.Nav
import eu.darken.butler.common.navigation.upgrade
import eu.darken.butler.main.ui.settings.previews
import eu.darken.butler.main.ui.settings.shortcuts
import eu.darken.butler.common.theming.ThemeColor
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemePalette
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.common.theming.ThemeStyle
import eu.darken.butler.common.ui.ViewModel4
import eu.darken.butler.main.core.GeneralSettings
import eu.darken.butler.main.core.effectiveTheme
import eu.darken.butler.main.core.themeState
import eu.darken.butler.main.core.motd.MotdSettings
import eu.darken.butler.provider.documents.core.DocumentsProviderSettings
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

@HiltViewModel
class GeneralSettingsViewModel
@Inject
constructor(
    dispatcherProvider: DispatcherProvider,
    private val generalSettings: GeneralSettings,
    private val guidedTourController: GuidedTourController,
    private val localeManager: LocaleManager,
    private val motdSettings: MotdSettings,
    private val documentsProviderSettings: DocumentsProviderSettings,
    private val mediaIndexSettings: MediaIndexSettings,
    private val upgradeRepo: UpgradeRepo,
) : ViewModel4(dispatcherProvider, logTag("Settings", "General", "ViewModel")) {

    val state = combine(
        generalSettings.themeState,
        flowOf(hasApiLevel(33)),
        generalSettings.isUpdateCheckEnabled.flow,
        motdSettings.isMotdEnabled.flow,
        generalSettings.isConfirmExitEnabled.flow,
        generalSettings.isDisplayCutoutAvoided.flow,
        documentsProviderSettings.isEnabled.flow,
        mediaIndexSettings.isEnabled.flow,
        upgradeRepo.upgradeInfo,
    ) { themeState, languageSwitcher, updateCheckEnabled, motdEnabled, confirmExitEnabled, avoidDisplayCutout, isDocumentsProviderEnabled, isMediaIndexEnabled, upgradeInfo ->
        State(
            // Locked rows show the theme the app actually uses.
            themeState = effectiveTheme(themeState, upgradeInfo.hasProAccess),
            showLanguageSwitcher = languageSwitcher,
            updateCheckEnabled = updateCheckEnabled,
            motdEnabled = motdEnabled,
            confirmExitEnabled = confirmExitEnabled,
            avoidDisplayCutout = avoidDisplayCutout,
            isDocumentsProviderEnabled = isDocumentsProviderEnabled,
            isMediaIndexEnabled = isMediaIndexEnabled,
            isUpgraded = upgradeInfo.hasProAccess,
        )
    }
        .asStateFlow()

    @SuppressLint("NewApi")
    fun showLanguagePicker() = launch {
        log(tag) { "showLanguagPicker()" }
        if (hasApiLevel(33)) {
            localeManager.showLanguagePicker()
        } else {
            throw IllegalStateException("This should not be clickable below API 33...")
        }
    }

    fun updateThemeMode(mode: ThemeMode) = launch {
        log(tag) { "updateThemeMode($mode)" }
        if (!upgradeRepo.hasProAccess()) return@launch
        generalSettings.themeMode.value(mode)
    }

    fun updateThemeStyle(style: ThemeStyle) = launch {
        log(tag) { "updateThemeStyle($style)" }
        if (!upgradeRepo.hasProAccess()) return@launch
        generalSettings.themeStyle.value(style)
    }

    fun updateThemeColor(color: ThemeColor) = launch {
        log(tag) { "updateThemeColor($color)" }
        if (!upgradeRepo.hasProAccess()) return@launch
        generalSettings.themeColor.value(color)
    }

    fun updateThemeCustom(seed: Int?, palette: ThemePalette) = launch {
        log(tag) { "updateThemeCustom($seed, $palette)" }
        if (!upgradeRepo.hasProAccess()) return@launch
        generalSettings.themeCustomSeed.value(seed)
        generalSettings.themeCustomPalette.value(palette)
    }

    fun onSuitColorSelected(color: Int?) = launch {
        log(tag) { "onSuitColorSelected($color)" }
        if (!upgradeRepo.hasProAccess()) return@launch
        generalSettings.mascotSuitColor.value(color)
    }

    fun updateUpdateCheckEnabled(enabled: Boolean) = launch {
        log(tag) { "updateUpdateCheckEnabled($enabled)" }
        generalSettings.isUpdateCheckEnabled.value(enabled)
    }

    fun updateMotdEnabled(enabled: Boolean) = launch {
        log(tag) { "updateMotdEnabled($enabled)" }
        motdSettings.isMotdEnabled.value(enabled)
    }

    fun updateConfirmExitEnabled(enabled: Boolean) = launch {
        log(tag) { "updateConfirmExitEnabled($enabled)" }
        generalSettings.isConfirmExitEnabled.value(enabled)
    }

    fun updateAvoidDisplayCutout(enabled: Boolean) = launch {
        log(tag) { "updateAvoidDisplayCutout($enabled)" }
        generalSettings.isDisplayCutoutAvoided.value(enabled)
    }

    fun updateDocumentsProviderEnabled(enabled: Boolean) = launch {
        log(tag) { "updateDocumentsProviderEnabled($enabled)" }
        documentsProviderSettings.isEnabled.value(enabled)
    }

    fun updateMediaIndexEnabled(enabled: Boolean) = launch {
        log(tag) { "updateMediaIndexEnabled($enabled)" }
        mediaIndexSettings.isEnabled.value(enabled)
    }

    /** The only way back once the user picked "Disable all tours" from a tour's exit confirm. */
    fun resetGuidedTours() = launch {
        log(tag) { "resetGuidedTours()" }
        guidedTourController.reset()
    }

    fun upgradeButler() = launch {
        log(tag) { "upgradeButler()" }
        navTo(Nav.Main.upgrade())
    }

    fun navigateToPreviews() = launch {
        log(tag) { "navigateToPreviews()" }
        navTo(Nav.Settings.previews())
    }

    fun navigateToShortcuts() = launch {
        log(tag) { "navigateToShortcuts()" }
        navTo(Nav.Settings.shortcuts())
    }

    data class State(
        val themeState: ThemeState = ThemeState(),
        val showLanguageSwitcher: Boolean = false,
        val updateCheckEnabled: Boolean = false,
        val motdEnabled: Boolean = false,
        val confirmExitEnabled: Boolean = true,
        val avoidDisplayCutout: Boolean = false,
        val isDocumentsProviderEnabled: Boolean = true,
        val isMediaIndexEnabled: Boolean = true,
        val isUpgraded: Boolean = false,
    )
}
