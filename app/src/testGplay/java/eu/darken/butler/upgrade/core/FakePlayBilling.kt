package eu.darken.butler.upgrade.core

import android.app.Activity
import androidx.work.Data
import androidx.work.ListenableWorker
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.Offer
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.ProProduct
import eu.darken.entitlement.play.AckSweepResult
import eu.darken.entitlement.play.BusyState
import eu.darken.entitlement.play.LaunchResult
import eu.darken.entitlement.play.OffersResult
import eu.darken.entitlement.play.PlayBilling
import eu.darken.entitlement.play.PurchaseCheck
import eu.darken.entitlement.play.PurchaseOutcome
import eu.darken.entitlement.play.RestoreResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import testhelpers.entitlement.TestEntitlement

/** A scriptable [PlayBilling] for the app's tests: every answer is a property the test sets. */
class FakePlayBilling(
    view: EntitlementView = TestEntitlement.freeView(),
) : PlayBilling {

    val viewState = MutableStateFlow(view)
    override val views: StateFlow<EntitlementView> = viewState
    override fun snapshot(): EntitlementView = viewState.value
    override suspend fun firstFrame(): EntitlementView = viewState.value

    var decision: () -> ProDecision = {
        val current = viewState.value
        if (current.entitlement.isPro) ProDecision.Granted(current) else ProDecision.Denied(current)
    }

    override suspend fun decide(): ProDecision = decision()

    var revalidations = 0
        private set

    override fun revalidate() {
        revalidations++
    }

    var restoreAnswer: suspend (timeoutMs: Long) -> RestoreResult = { RestoreResult.NothingFound(viewState.value) }
    override suspend fun restore(timeoutMs: Long): RestoreResult = restoreAnswer(timeoutMs)

    var offersAnswer: suspend () -> OffersResult = { OffersResult.Loaded(emptyList(), emptyList()) }
    var offersCalls = 0
        private set

    override suspend fun offers(timeoutMs: Long): OffersResult {
        offersCalls++
        return offersAnswer()
    }

    var statusAnswer: suspend (ProProduct) -> PurchaseCheck = { PurchaseCheck.Clear }
    override suspend fun purchaseStatus(target: ProProduct, timeoutMs: Long): PurchaseCheck = statusAnswer(target)

    val launches = mutableListOf<Pair<ProProduct, Offer?>>()
    var launchAnswer: suspend (ProProduct, Offer?) -> LaunchResult = { _, _ -> LaunchResult.SheetShown(1L) }

    override suspend fun launch(activity: Activity, target: ProProduct, offer: Offer?): LaunchResult {
        launches += target to offer
        return launchAnswer(target, offer)
    }

    val outcomes = Channel<PurchaseOutcome>(Channel.UNLIMITED)
    override val purchaseOutcomes: Flow<PurchaseOutcome> = outcomes.receiveAsFlow()

    val busyState = MutableStateFlow<BusyState>(BusyState.Idle)
    override val busy: StateFlow<BusyState> = busyState

    var sweepAnswer: suspend () -> AckSweepResult = { AckSweepResult.COMPLETE }
    override suspend fun ensureAllAcknowledged(): AckSweepResult = sweepAnswer()

    data class AckRun(val inputData: Data, val runAttemptCount: Int)

    val ackRuns = mutableListOf<AckRun>()
    var ackWorkAnswer: (AckRun) -> ListenableWorker.Result = { ListenableWorker.Result.success() }

    override suspend fun runAckWork(inputData: Data, runAttemptCount: Int): ListenableWorker.Result {
        val run = AckRun(inputData, runAttemptCount)
        synchronized(ackRuns) { ackRuns += run }
        return ackWorkAnswer(run)
    }

    var diagnosticsAnswer: suspend () -> String = { "fake" }
    override suspend fun diagnostics(): String = diagnosticsAnswer()
}
