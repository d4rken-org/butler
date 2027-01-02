package eu.darken.butler.upgrade.ui

import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.entitlement.play.PlayBilling
import eu.darken.entitlement.play.PurchaseOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single consumer of [PlayBilling.purchaseOutcomes]. The acquisition and the manage screen can both be alive, and
 * an outcome can arrive before the screen that launched learns its launch id, so outcomes are held for whoever claims
 * that id, the oldest dropped past [KEPT].
 *
 * An outcome without a launch id is dropped: in entitlement 0.1.0-rc.4 that means no sheet had opened in this process
 * yet, so it can't be the ending of a purchase a screen started.
 */
@Singleton
class PurchaseOutcomeRelay @Inject constructor(
    @AppScope appScope: CoroutineScope,
    billing: PlayBilling,
) {
    class Held(val seq: Long, val outcome: PurchaseOutcome)

    private val seqs = AtomicLong()
    private val held = MutableStateFlow<List<Held>>(emptyList())

    init {
        billing.purchaseOutcomes
            .onEach { outcome ->
                if (outcome.launchId == null) {
                    log(TAG) { "Dropping $outcome: no sheet opened yet" }
                    return@onEach
                }
                log(TAG) { "Outcome: $outcome" }
                val entry = Held(seqs.incrementAndGet(), outcome)
                held.update { (it + entry).takeLast(KEPT) }
            }
            .launchIn(appScope)
    }

    /** Outcomes of [launchId], each delivered once, earlier arrivals included. */
    fun claim(launchId: Long): Flow<PurchaseOutcome> = held
        .mapNotNull { entries -> entries.firstOrNull { it.outcome.launchId == launchId } }
        .mapNotNull { entry -> entry.outcome.takeIf { remove(entry.seq) } }

    private fun remove(seq: Long): Boolean {
        var removed = false
        held.update { current ->
            removed = current.any { it.seq == seq }
            if (removed) current.filterNot { it.seq == seq } else current
        }
        return removed
    }

    companion object {
        private const val KEPT = 16
        private val TAG = logTag("Upgrade", "Gplay", "OutcomeRelay")
    }
}
