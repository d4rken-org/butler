package eu.darken.butler.main.core

import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The theme the app shows. Theme settings need Pro, so a confirmed free user gets the defaults;
 * the stored choices stay untouched for when Pro comes back.
 */
@Singleton
class AppTheme @Inject constructor(
    @AppScope appScope: CoroutineScope,
    generalSettings: GeneralSettings,
    upgradeRepo: UpgradeRepo,
) {
    val state: StateFlow<ThemeState> = combine(
        generalSettings.themeState,
        // Unknown counts as Pro, so the stored theme shows until a lookup confirms otherwise.
        upgradeRepo.upgradeInfo.map { it.hasProAccess }.onStart { emit(true) }.distinctUntilChanged(),
    ) { stored, hasProAccess -> effectiveTheme(stored, hasProAccess) }
        .stateIn(appScope, SharingStarted.Eagerly, generalSettings.themeStateBlocking)

    /** For callers that can't suspend: activity creation, preview capture, cache keys. */
    val current: ThemeState
        get() = state.value
}

fun effectiveTheme(stored: ThemeState, hasProAccess: Boolean): ThemeState =
    if (hasProAccess) stored else ThemeState()
