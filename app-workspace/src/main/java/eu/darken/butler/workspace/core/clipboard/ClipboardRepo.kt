package eu.darken.butler.workspace.core.clipboard

import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.ProGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.uuid.Uuid

@Singleton
class ClipboardRepo @Inject constructor(
    private val clipboardSettings: ClipboardSettings,
    private val proGate: ProGate,
    visibleLimit: ClipboardVisibleLimit,
) {

    private val lock = Mutex()
    private val _state = MutableStateFlow(State())

    /** Every clip held, including the ones [state] hides. For tracking what is in use, not for display. */
    val held: Flow<State> = _state

    /** Clips beyond the size that applies right now are hidden, not dropped. */
    val state: Flow<State> = combine(_state, visibleLimit.maxItems) { state, maxItems ->
        state.copy(entries = state.entries.take(maxItems))
    }

    /**
     * Trims [held] to the size the decision allows. Without a decision nothing is trimmed: a clip
     * that may belong to a paying user is not destroyed on a guess, the next decided add trims.
     */
    suspend fun add(clip: ClipboardClip) {
        val decision = proGate.decide()
        val maxItems = clipboardSettings.maxItemsFor(decision)
        lock.withLock {
            log(TAG, INFO) { "Adding entry $clip (maxItems=$maxItems, decision=${decision.label()})" }
            val entries = listOf(clip) + _state.value.entries
            _state.value = _state.value.copy(
                entries = if (maxItems != null) entries.take(maxItems) else entries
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
     * is left alone; the caller removes it once the move it stands for has happened. Without a
     * decision the removal is skipped for this paste.
     */
    suspend fun consumeAfterPaste(clip: ClipboardClip) {
        if (clip is ClipboardClip.Paths && clip.mode == ClipboardClip.Paths.Mode.CUT) return
        when (clipboardSettings.removeOnPasteFor(proGate.decide())) {
            true -> remove(clip.id)
            false -> {}
            null -> log(TAG, INFO) { "consumeAfterPaste(): no entitlement decision, keeping ${clip.id}" }
        }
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

        // Spelled out: class names are renamed in obfuscated builds.
        private fun ProDecision.label(): String = when (this) {
            is ProDecision.Granted -> "granted"
            is ProDecision.Denied -> "denied"
            is ProDecision.Unresolved -> "unresolved"
        }
    }
}
