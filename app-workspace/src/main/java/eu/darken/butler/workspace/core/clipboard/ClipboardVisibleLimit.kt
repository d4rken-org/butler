package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.coroutine.AppScope
import eu.darken.entitlement.ProDisplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How many clips the clipboard shows right now: the stored size while the display says Pro, else the
 * free size. Display only: hiding never removes a clip, so it needs no decision.
 */
@Singleton
class ClipboardVisibleLimit @Inject constructor(
    @AppScope appScope: CoroutineScope,
    clipboardSettings: ClipboardSettings,
    proDisplay: ProDisplay,
) {
    // Shared, so a new subscriber starts from the current answer. Until it is known the free size
    // applies; the clipboard starts empty, so nothing visible is lost. Only the entitlement is shared:
    // the settings read stays with each subscriber, so a failing read reaches it instead of AppScope.
    private val isPro: StateFlow<Boolean> = proDisplay.views
        .map { it.entitlement.isPro }
        .distinctUntilChanged()
        .stateIn(appScope, SharingStarted.Eagerly, false)

    val maxItems: Flow<Int> = combine(clipboardSettings.maxItems.flow, isPro) { stored, pro ->
        if (pro) stored else ClipboardSettings.MAX_ITEMS_FREE_DEFAULT
    }
}
