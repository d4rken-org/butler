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
import eu.darken.entitlement.ProDecision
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
 * Remove-after-paste for one paste under [decision]. Changing it needs Pro, so a decided free user
 * gets the free default; the stored value is kept untouched for when Pro comes back. Null without a
 * decision: the removal is skipped for this paste, nothing is removed on a guess.
 *
 * Granted + stored false -> false, Denied -> true, Unresolved -> null.
 */
suspend fun ClipboardSettings.removeOnPasteFor(decision: ProDecision): Boolean? = when (decision) {
    is ProDecision.Granted -> removeOnPaste.value()
    is ProDecision.Denied -> ClipboardSettings.REMOVE_ON_PASTE_FREE_DEFAULT
    is ProDecision.Unresolved -> null
}

/**
 * How many clips an add keeps under [decision], gated like [removeOnPasteFor]. Null without a
 * decision: nothing is trimmed, the next decided add applies the limit.
 */
suspend fun ClipboardSettings.maxItemsFor(decision: ProDecision): Int? = when (decision) {
    is ProDecision.Granted -> maxItems.value()
    is ProDecision.Denied -> ClipboardSettings.MAX_ITEMS_FREE_DEFAULT
    is ProDecision.Unresolved -> null
}
