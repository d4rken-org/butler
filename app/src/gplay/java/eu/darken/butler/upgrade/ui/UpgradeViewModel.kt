package eu.darken.butler.upgrade.ui

import android.app.Activity
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.butler.common.BuildConfigWrap
import eu.darken.butler.common.WebpageTool
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.debug.logging.Logging.Priority.INFO
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.flow.SingleEventFlow
import eu.darken.butler.common.flow.combine
import eu.darken.butler.common.ui.ViewModel4
import eu.darken.butler.main.ui.settings.DestinationSettingsContactForm
import eu.darken.butler.upgrade.core.ButlerProducts
import eu.darken.butler.upgrade.core.billing.BillingFailureException
import eu.darken.butler.upgrade.core.billing.GplayBillingUnavailableException
import eu.darken.butler.upgrade.core.billing.GplayServiceUnavailableException
import eu.darken.butler.upgrade.core.billing.ItemAlreadyOwnedBillingException
import eu.darken.butler.upgrade.core.billing.OfferUnavailableBillingException
import eu.darken.butler.upgrade.core.billing.toAppError
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.Offer
import eu.darken.entitlement.ProProduct
import eu.darken.entitlement.ProductType
import eu.darken.entitlement.play.BillingFailure
import eu.darken.entitlement.play.BusyState
import eu.darken.entitlement.play.LaunchResult
import eu.darken.entitlement.play.OffersResult
import eu.darken.entitlement.play.PlayBilling
import eu.darken.entitlement.play.PurchaseCheck
import eu.darken.entitlement.play.PurchaseOutcome
import eu.darken.entitlement.play.RestoreResult
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.hours

@HiltViewModel(assistedFactory = UpgradeViewModel.Factory::class)
class UpgradeViewModel @AssistedInject constructor(
    // Butler binds the route via assisted injection (see UpgradeNavigation), not a SavedStateHandle.
    @Assisted private val manage: Boolean,
    dispatcherProvider: DispatcherProvider,
    private val billing: PlayBilling,
    private val outcomeRelay: PurchaseOutcomeRelay,
    private val webpageTool: WebpageTool,
) : ViewModel4(dispatcherProvider, logTag("Upgrade", "Gplay", "ViewModel")) {

    val events = SingleEventFlow<UpgradeEvents>()

    // The purchase this screen started and hasn't heard the end of yet. [id] is the sheet's launch id
    // once Play opened it. A purchase from the sheet ends it without an outcome: the product then
    // shows up owned or pending in the view. Not a data class: each launch is its own instance, so a
    // stale reference can't end a later launch of the same product.
    private class OwnLaunch(val product: ProProduct, val id: Long? = null)

    private val ownLaunch = MutableStateFlow<OwnLaunch?>(null)

    init {
        billing.revalidate()
        // The manage route is the ownership screen: Pro users are its audience, they must not be
        // bounced out. Only the acquisition route auto-closes once the user becomes Pro.
        if (!manage) {
            billing.views
                .filter { it.entitlement.isPro }
                .take(1)
                .onEach { navUp() }
                .launchInViewModel()
        }
        kotlinx.coroutines.flow.combine(ownLaunch, billing.views) { own, view -> own to view }
            .onEach { (own, view) ->
                if (own?.id == null) return@onEach
                val productId = own.product.id
                if (view.owned.any { productId in it.productIds } || view.pending.any { productId in it.productIds }) {
                    log(tag) { "Sheet ${own.id} ended with a purchase" }
                    endLaunch(own)
                }
            }
            .launchInViewModel()
        // Re-claims whenever the launch changes, so an outcome that arrived before SheetShown is picked up.
        ownLaunch
            .flatMapLatest { own ->
                val id = own?.id
                if (id == null) emptyFlow() else outcomeRelay.claim(id).map { own to it }
            }
            .onEach { (own, outcome) ->
                if (endLaunch(own)) onOutcome(outcome) else log(tag) { "Dropping $outcome of a finished launch" }
            }
            .launchInViewModel()
    }

    private fun endLaunch(own: OwnLaunch): Boolean = ownLaunch.compareAndSet(own, null)

    // ONE arbiter for every entitlement action of this screen (both purchase paths and restore).
    // The library serializes launches process-wide; this keeps a restore from racing a purchase.
    private val activeOp = MutableStateFlow<BusyOp?>(null)

    // One offers query per attempt, compared by identity. A quiet attempt keeps the previous answer on
    // screen until its own arrives. The StateFlow conflates: an attempt replaced before the query
    // collects it never runs.
    private class Attempt(val quiet: Boolean, val episode: Episode) {
        // Set once this attempt's answer has rendered: whether returning to the screen asks Play again.
        @Volatile var retryOnResume: Boolean? = null
    }

    // The dialogs one try has shown. Only the Retry button starts a new try; quiet attempts continue
    // it, so they never repeat a dialog the user already dismissed.
    private class Episode {
        private val shown = mutableSetOf<KClass<out Throwable>>()

        fun firstTime(error: Throwable): Boolean = shown.add(
            // Billing-unavailable opens the same dialog.
            if (error is GplayServiceUnavailableException) GplayServiceUnavailableException::class else error::class,
        )
    }

    private val attempts = MutableStateFlow(Attempt(quiet = false, episode = Episode()))

    // The attempt whose error this screen withheld because the user didn't need prices then.
    private var withheldFrom: Attempt? = null

    // Test seam: the diagnostics threshold compares wall-clock time, which coroutine test
    // dispatchers can't advance.
    internal var clock: () -> Long = { System.currentTimeMillis() }

    // Re-evaluates the diagnostics threshold when the episode crosses it: all other combined
    // flows are distinct-until-changed and can stay silent across the 24h boundary, which would
    // otherwise leave a long-lived ViewModel stuck on the quiet stage.
    private val graceTick: Flow<Unit> = billing.views
        .map { it.graceHintSinceMs }
        .distinctUntilChanged()
        .flatMapLatest { since ->
            flow {
                emit(Unit)
                if (since != null) {
                    val remaining = since + GRACE_DIAGNOSTICS_AFTER_MS - clock()
                    if (remaining > 0) {
                        delay(remaining)
                        emit(Unit)
                    }
                }
            }
        }

    private sealed interface Offers {
        val attempt: Attempt

        data class Pending(override val attempt: Attempt) : Offers
        data class Done(override val attempt: Attempt, val result: OffersResult) : Offers
    }

    private val offers: Flow<Offers> = attempts.flatMapLatest { attempt ->
        flow {
            if (!attempt.quiet) emit(Offers.Pending(attempt))
            val result = billing.offers()
            // Diagnosability: distinguishes "Play withheld the trial offer" from a matching problem
            // when users report a missing trial.
            log(tag) { "Offers from Play: $result" }
            emit(Offers.Done(attempt, result))
        }
    }

    internal val state: StateFlow<UpgradeUiState> = combine(
        offers,
        billing.views,
        graceTick,
        activeOp,
        billing.busy,
    ) { offers, view, _, vmOp, libraryBusy ->
        val isPro = view.entitlement.isPro
        val ownership = view.toOwnership()
        val hasPending = view.toPendingFlag()
        // Pro without any owned purchase == grace. Stage 1 (quiet "still active" line) shows
        // immediately; the diagnostics + restore CTA only once the unconfirmed episode has aged
        // past the threshold, so self-healing Play blips never surface them.
        val grace = if (isPro && !ownership.ownsAnything) {
            GraceHint(
                showDiagnostics = view.graceHintSinceMs?.let { clock() - it >= GRACE_DIAGNOSTICS_AFTER_MS } ?: false,
            )
        } else {
            null
        }
        // Owners and grace users don't depend on offer prices: their status and management
        // actions render immediately and price problems are not their problem. A user waiting on a
        // pending payment is in the same position: the card is their answer, and both offers are
        // locked anyway, so a price failure must not replace it with an error screen.
        val priceIndependent = ownership.ownsAnything || grace != null || hasPending

        val attempt = offers.attempt
        // This combine re-runs on every upstream change: each dialog shows once per episode.
        fun report(error: Throwable) {
            if (attempt.episode.firstTime(error)) errorEvents.tryEmit(error)
        }
        val done = (offers as? Offers.Done)?.result
        attempt.retryOnResume = when (done) {
            null -> null
            is OffersResult.Failed -> true
            // Nothing to sell puts the screen in the unavailable state, which a resume retries too.
            is OffersResult.Loaded -> done.failure != null ||
                (done.offers.isEmpty() && done.unavailable.isNotEmpty() && !priceIndependent)
        }
        // Entitlement-dependent UI never renders from a view Play hasn't answered for yet: fast
        // offers must not flash acquisition offers at an owner. A failed offers query is itself a
        // can't-reach-Play outcome and may resolve to Unavailable/grace without waiting.
        val offersFailed = done is OffersResult.Failed
        if (!view.settled && !offersFailed) return@combine UpgradeUiState.Loading
        // Acquisition renders with prices; owners and grace users render their status at once.
        if (done == null && !priceIndependent) return@combine UpgradeUiState.Loading

        val loaded = done as? OffersResult.Loaded
        val fullError: Throwable? = when {
            done is OffersResult.Failed -> done.cause.toAppError()
            loaded != null && loaded.offers.isEmpty() -> loaded.failure?.toAppError()
                // Play answered and simply has nothing to sell here (region, account eligibility,
                // pulled product): merchandising copy, not the connectivity advice.
                ?: loaded.unavailable.firstOrNull()?.let { OfferUnavailableBillingException(it, null) }
            else -> null
        }
        // One product type failed or has nothing to sell.
        val partialError = if (fullError == null && loaded != null) {
            loaded.failure?.toAppError()
                ?: loaded.unavailable.firstOrNull()?.let { OfferUnavailableBillingException(it, null) }
        } else {
            null
        }
        if (fullError != null || partialError != null) {
            if (priceIndependent) {
                withheldFrom = attempt
            } else if (attempt === withheldFrom) {
                // The user needs prices again (Pro ended, a pending payment was declined), and this
                // answer's error was never theirs to see. It may be long stale: ask Play again
                // instead of reporting it now. A newer attempt already running makes this a no-op.
                attempts.compareAndSet(attempt, Attempt(quiet = true, episode = attempt.episode))
                return@combine UpgradeUiState.Loading
            }
        }
        if (fullError != null) {
            // Grace users and owners are excluded: during an outage (exactly when grace matters)
            // they keep the Loaded presentation with their status/grace card.
            if (!priceIndependent) {
                report(fullError)
                return@combine UpgradeUiState.Unavailable(fullError)
            }
        } else if (partialError != null && !priceIndependent) {
            // Show what's available, surface the failure. Not for owners/grace: price errors aren't
            // their problem. Billing-unavailable is reported below; the failed half would only repeat it.
            if (view.entitlement != Entitlement.Free(FreeBasis.Unavailable)) report(partialError)
        }

        // Play said billing can't work on this device or account: tell a free user once, with the fix
        // action, instead of leaving them at an acquisition screen that can never complete.
        if (done != null && view.entitlement == Entitlement.Free(FreeBasis.Unavailable)) {
            report(GplayBillingUnavailableException(BillingFailureException(BillingFailure.Unavailable)))
        }

        toLoadedState(
            offers = loaded?.offers.orEmpty(),
            ownership = ownership,
            grace = grace,
            wasPreviouslyPro = view.everProAtMs != null && !isPro,
            hasPendingPurchase = hasPending,
            // This screen's own action wins; otherwise a launch started elsewhere (a previous
            // instance across a rotation) or the library's silent already-owned restore still
            // pauses the entitlement actions here.
            busy = vmOp ?: when (libraryBusy) {
                is BusyState.Launching -> libraryBusy.product.toBusyOp()
                is BusyState.Restoring -> BusyOp.RESTORE
                BusyState.Idle -> null
            },
        )
    }.safeStateIn(
        initialValue = UpgradeUiState.Loading,
        // Lazily (not WhileSubscribed): keep the offers cached for the VM lifetime so backgrounding
        // and returning doesn't drop the offer cards back to Loading and re-query.
        started = SharingStarted.Lazily,
        onError = { error -> UpgradeUiState.Unavailable(error) },
    )

    // The Retry button: a new episode, so a failure is reported again.
    fun retrySkuQuery() {
        log(tag) { "retrySkuQuery()" }
        attempts.value = Attempt(quiet = false, episode = Episode())
    }

    // Returning to the screen is the user's own "try again": a transient Play outage would
    // otherwise leave the retry card up, or an owner's price blank, until the screen is reopened.
    // Quiet, so a failure the user already dismissed doesn't come back as a second dialog. An attempt
    // whose answer hasn't rendered yet (a running lookup, a Retry not yet collected) is left alone.
    fun onResume() {
        log(tag) { "onResume()" }
        val current = attempts.value
        if (current.retryOnResume == true) {
            attempts.compareAndSet(current, Attempt(quiet = true, episode = current.episode))
        }
    }

    // Acquires this screen's single action slot. The library's own single-flight covers launches
    // from other screens; this only avoids the pointless tap.
    private fun acquireOp(op: BusyOp): Boolean {
        if (billing.busy.value != BusyState.Idle) {
            log(tag) { "$op ignored, the purchase flow is busy: ${billing.busy.value}" }
            return false
        }
        if (!activeOp.compareAndSet(expect = null, update = op)) {
            log(tag) { "$op ignored, ${activeOp.value} is already in progress" }
            return false
        }
        return true
    }

    fun onGoIap(activity: Activity) {
        log(tag) { "onGoIap($activity)" }
        startPurchase(activity, BusyOp.IAP, ButlerProducts.IAP, null)
    }

    fun onGoSubscription(activity: Activity) {
        log(tag) { "onGoSubscription($activity)" }
        startPurchase(activity, BusyOp.SUBSCRIPTION, ButlerProducts.SUBSCRIPTION, ButlerProducts.SUB_BASE_OFFER)
    }

    fun onGoSubscriptionTrial(activity: Activity) {
        log(tag) { "onGoSubscriptionTrial($activity)" }
        startPurchase(activity, BusyOp.SUBSCRIPTION, ButlerProducts.SUBSCRIPTION, ButlerProducts.SUB_TRIAL_OFFER)
    }

    // The library runs the purchase check (fresh lookup, pending payments, renewing subscriptions,
    // ownership) inside launch() and opens the sheet only when it is clear.
    private fun startPurchase(activity: Activity, op: BusyOp, product: ProProduct, offer: Offer?) = launch {
        if (!acquireOp(op)) return@launch
        val own = OwnLaunch(product = product)
        ownLaunch.value = own
        try {
            val result = billing.launch(activity, product, offer)
            if (result is LaunchResult.SheetShown) {
                ownLaunch.compareAndSet(own, OwnLaunch(product, result.launchId))
            } else {
                endLaunch(own)
            }
            onLaunchResult(result)
        } catch (e: Throwable) {
            endLaunch(own)
            throw e
        } finally {
            activeOp.value = null
        }
    }

    private fun onLaunchResult(result: LaunchResult) {
        log(tag, INFO) { "Launch: $result" }
        when (result) {
            is LaunchResult.SheetShown -> {}
            LaunchResult.AlreadyBusy, LaunchResult.Cancelled -> {}
            is LaunchResult.Blocked -> onBlocked(result.check)
            // Play said already owned and the silent restore found it: the screen re-renders (or
            // closes) on the view, nothing to say.
            is LaunchResult.AlreadyOwnedRestored -> {}
            // Play refuses to re-sell while a payment is processing; restoring can't help.
            LaunchResult.AlreadyOwnedPending -> events.tryEmit(UpgradeEvents.PurchasePending)
            // Couldn't reconcile (account mismatch, Play quirk): the already-owned dialog with its restore tips.
            is LaunchResult.AlreadyOwnedUnreconciled ->
                errorEvents.tryEmit(ItemAlreadyOwnedBillingException(BillingFailureException(result.cause)))
            is LaunchResult.Failed -> errorEvents.tryEmit(result.cause.toAppError())
        }
    }

    private fun onBlocked(check: PurchaseCheck) {
        when (check) {
            // The fresh check found an owned upgrade: the screen re-renders to the ownership state
            // and the restore-success toast explains why nothing launched.
            is PurchaseCheck.AlreadyPro -> events.tryEmit(UpgradeEvents.RestoreSucceeded)
            PurchaseCheck.RenewingSubscription -> events.tryEmit(UpgradeEvents.SubscriptionStillRenewing)
            PurchaseCheck.PaymentPending -> events.tryEmit(UpgradeEvents.PurchasePending)
            is PurchaseCheck.CouldNotVerify -> when (check.cause) {
                BillingFailure.Timeout -> events.tryEmit(UpgradeEvents.PurchaseCheckFailed)
                else -> errorEvents.tryEmit(check.cause.toAppError())
            }
            PurchaseCheck.Clear -> {}
        }
    }

    private fun onOutcome(outcome: PurchaseOutcome) {
        log(tag, INFO) { "Sheet ended: $outcome" }
        when (val kind = outcome.kind) {
            PurchaseOutcome.Kind.Cancelled -> {}
            // The library reconciles it with a silent lookup; the view follows.
            PurchaseOutcome.Kind.AlreadyOwned -> {}
            // Play showed its own "Declined" sheet; a dialog on top would only repeat it.
            PurchaseOutcome.Kind.PaymentDeclined -> {}
            is PurchaseOutcome.Kind.Failed -> errorEvents.tryEmit(kind.cause.toAppError())
        }
    }

    fun onManageSubscription() {
        log(tag) { "onManageSubscription()" }
        webpageTool.open(PLAY_SUBSCRIPTION_SITE)
    }

    fun onContactSupport() {
        log(tag) { "onContactSupport()" }
        // The guided support form, not a bare mailto: it attaches version and Pro context, which
        // is exactly what purchase troubleshooting needs.
        navTo(DestinationSettingsContactForm)
    }

    fun restorePurchase() = launch {
        // Single-flight: repeated taps must not stack restores and duplicate result dialogs, and a
        // restore must not run alongside a purchase either.
        if (!acquireOp(BusyOp.RESTORE)) return@launch
        log(tag) { "restorePurchase()" }

        try {
            // Minimum visible duration, not a fixed add-on: the pad runs CONCURRENTLY with the
            // real Play query, so a fast check gets stretched to a believable length while a slow
            // one gains nothing. A sub-second round-trip reads as "nothing was checked".
            val restored = coroutineScope {
                val minVisible = async { delay(RESTORE_MIN_VISIBLE_MS) }
                val result = billing.restore(RESTORE_TIMEOUT_MS)
                minVisible.await()
                result
            }
            when (restored) {
                // Explicit feedback: on the ownership screen a successful restore changes nothing
                // visible (the user already is Pro), so silence reads as "broken".
                is RestoreResult.Restored -> events.tryEmit(UpgradeEvents.RestoreSucceeded)
                // Play found the purchase, it just hasn't been paid for yet.
                is RestoreResult.PaymentPending -> events.tryEmit(UpgradeEvents.PurchasePending)
                // Play answered for both product types and had nothing: troubleshooting applies.
                is RestoreResult.NothingFound -> events.tryEmit(UpgradeEvents.RestoreFailed)
                is RestoreResult.Inconclusive -> {
                    log(tag, WARN) { "Restore inconclusive: ${restored.cause}" }
                    when {
                        // Ownership is unknown, not absent: a recent owner in grace, a check that
                        // didn't finish in time, or one that only half answered.
                        restored.view.entitlement.isPro ||
                            restored.cause == BillingFailure.Timeout ||
                            restored.partial -> events.tryEmit(UpgradeEvents.RestoreInconclusive)
                        // Play failed entirely for a user without Pro: the classified error, with its fix action.
                        else -> errorEvents.tryEmit(restored.cause.toAppError())
                    }
                }
            }
        } finally {
            // Reset only after result handling, so the single-flight guard covers the whole action.
            activeOp.value = null
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(manage: Boolean): UpgradeViewModel
    }

    companion object {
        private const val RESTORE_TIMEOUT_MS = 15_000L

        // Floor for how long a manual restore visibly runs (spinner up, result held back). Long
        // enough that the user believes a round-trip to Play happened, short enough not to drag.
        internal const val RESTORE_MIN_VISIBLE_MS = 1_500L

        // How long an unconfirmed grace episode must last before the grace card shows its
        // diagnostics: long enough that self-healing Play blips stay invisible, short enough to
        // leave most of the 7-day subscription grace for the user to act in.
        internal val GRACE_DIAGNOSTICS_AFTER_MS = 24.hours.inWholeMilliseconds

        // Play's management page for our subscription specifically; harmless without a matching
        // sub on the account (Play falls back to the general subscription list).
        internal val PLAY_SUBSCRIPTION_SITE =
            "https://play.google.com/store/account/subscriptions" +
                "?sku=${ButlerProducts.SUBSCRIPTION.id}&package=${BuildConfigWrap.APPLICATION_ID}"

        private fun ProProduct.toBusyOp(): BusyOp = when (type) {
            ProductType.SUBSCRIPTION -> BusyOp.SUBSCRIPTION
            ProductType.ONE_TIME -> BusyOp.IAP
        }
    }
}
