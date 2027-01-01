package eu.darken.butler.upgrade.core

import dagger.Lazy
import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.debug.Bugs
import eu.darken.butler.common.debug.logging.Logging.Priority
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log as butlerLog
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.main.core.CurriculumVitae
import eu.darken.entitlement.EntitlementHooks
import eu.darken.entitlement.LogPriority
import eu.darken.entitlement.ProState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GplayEntitlementHooks @Inject constructor(
    @AppScope appScope: CoroutineScope,
    private val curriculumVitae: Lazy<CurriculumVitae>,
) : EntitlementHooks {

    // The library calls onProStateChanged in commit order; one consumer keeps the history writes in that order,
    // which separate launches would not.
    private val proStates = Channel<ProState>(Channel.UNLIMITED)

    init {
        appScope.launch {
            for (state in proStates) {
                try {
                    curriculumVitae.get().updateProState(state.toHistoryState())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    butlerLog(TAG, WARN) { "Failed to record pro state $state: ${e.asLog()}" }
                }
            }
        }
    }

    override fun log(priority: LogPriority, tag: String, message: () -> String) {
        butlerLog(logTag("Upgrade", "Gplay", tag), priority.toButler(), message = message)
    }

    override fun reportBug(error: Throwable) {
        Bugs.report(error)
    }

    override fun onProStateChanged(state: ProState) {
        proStates.trySend(state)
    }

    companion object {
        private val TAG = logTag("Upgrade", "Gplay", "Hooks")

        internal fun ProState.toHistoryState(): CurriculumVitae.ProState = when (this) {
            ProState.PURCHASED -> CurriculumVitae.ProState.PURCHASED
            ProState.GRACE -> CurriculumVitae.ProState.GRACE
            ProState.FREE -> CurriculumVitae.ProState.FREE
        }

        private fun LogPriority.toButler(): Priority = when (this) {
            LogPriority.VERBOSE -> Priority.VERBOSE
            LogPriority.DEBUG -> Priority.DEBUG
            LogPriority.INFO -> Priority.INFO
            LogPriority.WARN -> Priority.WARN
            LogPriority.ERROR -> Priority.ERROR
        }
    }
}
