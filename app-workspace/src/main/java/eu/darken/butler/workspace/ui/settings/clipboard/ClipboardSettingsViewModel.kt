package eu.darken.butler.workspace.ui.settings.clipboard

import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.flow.combine
import eu.darken.butler.common.navigation.Nav
import eu.darken.butler.common.navigation.upgrade
import eu.darken.butler.common.ui.ViewModel4
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import eu.darken.butler.workspace.core.clipboard.ClipboardSettings
import javax.inject.Inject

@HiltViewModel
class ClipboardSettingsViewModel @Inject constructor(
    dispatcherProvider: DispatcherProvider,
    private val clipboardSettings: ClipboardSettings,
    private val upgradeRepo: UpgradeRepo,
) : ViewModel4(dispatcherProvider, logTag("Clipboard", "Settings", "Screen", "VM")) {

    val state = combine(
        clipboardSettings.removeOnPaste.flow,
        clipboardSettings.maxItems.flow,
        upgradeRepo.upgradeInfo,
    ) { removeOnPaste, maxItems, upgradeInfo ->
        val pro = upgradeInfo.hasProAccess
        // Locked rows show what the clipboard actually does: without Pro that is the free default.
        State(
            removeOnPaste = if (pro) removeOnPaste else ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT,
            maxItems = if (pro) maxItems else ClipboardSettings.MAX_ITEMS_FREE_DEFAULT,
            isUpgraded = pro,
        )
    }.asStateFlow()

    // A tap from a frame drawn before Pro lapsed must not overwrite what a resubscriber gets back.
    fun setRemoveOnPaste(enabled: Boolean) = launch {
        if (!upgradeRepo.hasProAccess()) return@launch
        clipboardSettings.removeOnPaste.value(enabled)
    }

    fun setMaxItems(count: Int) = launch {
        if (!upgradeRepo.hasProAccess()) return@launch
        clipboardSettings.maxItems.value(count)
    }

    fun upgradeButler() = launch {
        navTo(Nav.Main.upgrade())
    }

    data class State(
        val removeOnPaste: Boolean,
        val maxItems: Int,
        val isUpgraded: Boolean,
    )
}
