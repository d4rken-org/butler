package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import eu.darken.butler.common.coroutine.AppScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.uuid.Uuid

@Singleton
class ClipboardRepo @Inject constructor(
    private val clipboardSettings: ClipboardSettings,
    private val upgradeRepo: UpgradeRepo,
    @AppScope appScope: CoroutineScope,
) {

    private val lock = Mutex()
    private val _state = MutableStateFlow(State())

    /** Every clip held, including the ones [state] hides. For tracking what is in use, not for display. */
    val held: Flow<State> = _state

    // Shared, so a new subscriber starts from the current answer; only the very first one is unknown,
    // which counts as Pro like effectiveMaxItems().
    private val hasProAccess: StateFlow<Boolean> = upgradeRepo.upgradeInfo
        .map { it.hasProAccess }
        .stateIn(appScope, SharingStarted.Eagerly, true)

    private val effectiveMaxItems: Flow<Int> = combine(clipboardSettings.maxItems.flow, hasProAccess) { stored, pro ->
        if (pro) stored else ClipboardSettings.MAX_ITEMS_FREE_DEFAULT
    }

    /** Clips beyond the size that applies right now are hidden, not dropped. */
    val state: Flow<State> = combine(_state, effectiveMaxItems) { state, maxItems ->
        state.copy(entries = state.entries.take(maxItems))
    }

    suspend fun add(clip: ClipboardClip) {
        val maxItems = clipboardSettings.effectiveMaxItems(upgradeRepo)
        lock.withLock {
            log(TAG, INFO) { "Adding entry $clip" }
            _state.value = _state.value.copy(
                entries = (listOf(clip) + _state.value.entries.toMutableList()).take(maxItems)
            )
        }
    }

    suspend fun remove(id: Uuid) = lock.withLock {
        log(TAG, INFO) { "Removing entry with id $id" }
        _state.value = _state.value.copy(
            entries = _state.value.entries.filter { it.id != id }
        )
    }

    /**
     * After a successful paste of [clip]: removes it when remove-after-paste applies. A cut clip
     * is left alone; the caller removes it once the move it stands for has happened.
     */
    suspend fun consumeAfterPaste(clip: ClipboardClip) {
        if (clip is ClipboardClip.Paths && clip.mode == ClipboardClip.Paths.Mode.CUT) return
        if (clipboardSettings.effectiveRemoveOnPaste(upgradeRepo)) remove(clip.id)
    }

    suspend fun clear() = lock.withLock {
        log(TAG, INFO) { "Clearing clipboard" }
        _state.value = State()
    }

    data class State(
        val entries: List<ClipboardClip> = emptyList(),
    )

    companion object {
        private val TAG = logTag("Workspace", "Clipboard", "Repo")
    }
}