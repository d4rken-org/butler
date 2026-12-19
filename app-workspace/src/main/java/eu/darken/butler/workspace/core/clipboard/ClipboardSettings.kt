package eu.darken.butler.workspace.core.clipboard

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.datastore.PreferenceScreenData
import eu.darken.butler.common.datastore.PreferenceStoreMapper
import eu.darken.butler.common.datastore.createValue
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ClipboardSettings @Inject constructor(
    @ApplicationContext private val context: Context,
) : PreferenceScreenData {

    private val Context.dataStore by preferencesDataStore(name = "clipboard_settings")

    override val dataStore: DataStore<Preferences>
        get() = context.dataStore

    val removeOnPaste = dataStore.createValue("clipboard.remove.on.paste", REMOVE_ON_PASTE_FREE_DEFAULT)

    val maxItems = dataStore.createValue("clipboard.max.items", MAX_ITEMS_FREE_DEFAULT)

    override val mapper = PreferenceStoreMapper(
        removeOnPaste,
        maxItems,
    )

    companion object {
        internal val TAG = logTag("Clipboard", "Settings")

        /** What remove-after-paste does without Pro, whatever is stored. */
        const val REMOVE_ON_PASTE_FREE_DEFAULT = true

        /** How many clips the clipboard keeps without Pro, whatever is stored. */
        const val MAX_ITEMS_FREE_DEFAULT = 3
    }
}

/**
 * Remove-after-paste as it applies right now. Changing it needs Pro, so for a confirmed free user
 * it is the free default; the stored value is kept untouched for when Pro comes back.
 */
suspend fun ClipboardSettings.effectiveRemoveOnPaste(upgradeRepo: UpgradeRepo): Boolean {
    val stored = removeOnPaste.value()
    if (stored == ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT) return stored
    return if (upgradeRepo.hasProAccess()) stored else ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT
}

/** The clipboard size as it applies right now, gated like [effectiveRemoveOnPaste]. */
suspend fun ClipboardSettings.effectiveMaxItems(upgradeRepo: UpgradeRepo): Int {
    val stored = maxItems.value()
    if (stored == ClipboardSettings.MAX_ITEMS_FREE_DEFAULT) return stored
    return if (upgradeRepo.hasProAccess()) stored else ClipboardSettings.MAX_ITEMS_FREE_DEFAULT
}
