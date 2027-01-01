package eu.darken.butler.main.core

import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.theming.ThemeState
import eu.darken.entitlement.ProDisplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The theme the app shows. Theme settings need Pro, so without it the defaults apply; the stored
 * choices stay untouched for when Pro comes back.
 */
@Singleton
class AppTheme @Inject constructor(
    @AppScope appScope: CoroutineScope,
    generalSettings: GeneralSettings,
    proDisplay: ProDisplay,
) {
    val state: StateFlow<ThemeState> = combine(
        generalSettings.themeState,
        proDisplay.views.map { it.entitlement.isPro }.distinctUntilChanged(),
    ) { stored, isPro -> effectiveTheme(stored, isPro) }
        .stateIn(
            appScope,
            SharingStarted.Eagerly,
            // The first activity is themed from this before any flow runs. firstFrame() waits only
            // for the local history read, bounded, rather than guessing either way.
            effectiveTheme(
                generalSettings.themeStateBlocking,
                runBlocking { proDisplay.firstFrame() }.entitlement.isPro,
            ),
        )

    /** For callers that can't suspend: activity creation, preview capture, cache keys. */
    val current: ThemeState
        get() = state.value
}

fun effectiveTheme(stored: ThemeState, isPro: Boolean): ThemeState =
    if (isPro) stored else ThemeState()
