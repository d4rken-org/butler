package eu.darken.butler.upgrade.ui

import android.app.Activity
import eu.darken.butler.common.WebpageTool
import eu.darken.butler.common.navigation.NavEvent
import eu.darken.butler.main.ui.settings.DestinationSettingsContactForm
import eu.darken.butler.upgrade.core.ButlerProducts
import eu.darken.butler.upgrade.core.FakePlayBilling
import eu.darken.butler.upgrade.core.billing.BillingFailureException
import eu.darken.butler.upgrade.core.billing.GplayBillingUnavailableException
import eu.darken.butler.upgrade.core.billing.GplayServiceUnavailableException
import eu.darken.butler.upgrade.core.billing.InternalBillingException
import eu.darken.butler.upgrade.core.billing.ItemAlreadyOwnedBillingException
import eu.darken.butler.upgrade.core.billing.NetworkBillingException
import eu.darken.butler.upgrade.core.billing.OfferUnavailableBillingException
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.Offer
import eu.darken.entitlement.OwnedPurchase
import eu.darken.entitlement.PendingPayment
import eu.darken.entitlement.ProBasis
import eu.darken.entitlement.ProProduct
import eu.darken.entitlement.Source
import eu.darken.entitlement.play.BillingFailure
import eu.darken.entitlement.play.BusyState
import eu.darken.entitlement.play.LaunchResult
import eu.darken.entitlement.play.OffersResult
import eu.darken.entitlement.play.ProductOffer
import eu.darken.entitlement.play.PurchaseCheck
import eu.darken.entitlement.play.PurchaseOutcome
import eu.darken.entitlement.play.RestoreResult
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.TestApplication
import testhelpers.coroutine.TestDispatcherProvider
import testhelpers.coroutine.runTest2
import testhelpers.entitlement.TestEntitlement
import kotlin.time.Duration.Companion.hours

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestApplication::class)
class UpgradeViewModelTest : BaseTest() {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `service timeout becomes unavailable state and error event instead of crashing`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.Timeout) }
        }

        val vm = buildVm(billing)

        val unavailableState = async {
            vm.state.first { it is UpgradeUiState.Unavailable }
        }
        val forwardedError = async { vm.errorEvents.first() }

        advanceUntilIdle()

        unavailableState.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        forwardedError.await().shouldBeInstanceOf<GplayServiceUnavailableException>()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Unavailable>()

        billing.offersCalls shouldBe 1
    }

    @Test
    fun `a slow but healthy Play store loads instead of tripping the timeout`() = runTest2(
        context = testDispatcher,
    ) {
        // The first-ever billing query after Play sign-in measured 8.5s on-device: the old 5s
        // timeout turned that healthy store into a false "Play unavailable".
        val billing = FakePlayBilling().apply {
            offersAnswer = {
                delay(9_000)
                OffersResult.Loaded(emptyList(), emptyList())
            }
        }

        val vm = buildVm(billing)

        val loaded = async { vm.state.first { it is UpgradeUiState.Loaded } }
        advanceUntilIdle()

        loaded.await().shouldBeInstanceOf<UpgradeUiState.Loaded>()
    }

    @Test
    fun `retry recovers the screen after a full unavailable episode`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            // The first generation fails; the retried generation succeeds.
            offersAnswer = {
                if (offersCalls < 2) {
                    OffersResult.Failed(BillingFailure.ServiceUnavailable)
                } else {
                    OffersResult.Loaded(emptyList(), emptyList())
                }
            }
        }
        val vm = buildVm(billing)

        val unavailable = async { vm.state.first { it is UpgradeUiState.Unavailable } }
        advanceUntilIdle()
        unavailable.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()

        // Without the retry, the Lazily-cached failure bricked the screen for the VM lifetime.
        vm.retrySkuQuery()
        val loaded = async { vm.state.first { it is UpgradeUiState.Loaded } }
        advanceUntilIdle()

        loaded.await().shouldBeInstanceOf<UpgradeUiState.Loaded>()
        billing.offersCalls shouldBe 2
    }

    @Test
    fun `onResume retries the query after a failure`() = runTest2(
        context = testDispatcher,
    ) {
        // MainActivity's per-resume refresh only covers the entitlement -- coming back to the screen
        // after a Play outage has to re-run the screen-local offers query too.
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        // WhileSubscribed: without a live subscriber the retry has no upstream to re-run.
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        billing.offersCalls shouldBe 1

        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 2
    }

    @Test
    fun `onResume does not re-query when offers are already loaded`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)

        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        billing.offersCalls shouldBe 1

        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 1
    }

    @Test
    fun `a resume retry that fails again doesn't show the same dialog twice`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.Unavailable) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val states = mutableListOf<UpgradeUiState>()
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { states.add(it) } }
        advanceUntilIdle()
        errors shouldHaveSize 1
        states.clear()

        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 2
        errors shouldHaveSize 1
        // The error card stays up while the retry runs instead of dropping back to Loading.
        states.none { it is UpgradeUiState.Loading }.shouldBeTrue()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `a quiet retry that half recovers doesn't repeat the dialog either`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = {
                when (offersCalls) {
                    2 -> OffersResult.Loaded(listOf(subOffer), listOf(ButlerProducts.IAP), BillingFailure.ServiceUnavailable)
                    else -> OffersResult.Failed(BillingFailure.ServiceUnavailable)
                }
            }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.onResume()
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().subscriptionPrice shouldBe subOffer.formattedPrice

        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 3
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        errors.single().shouldBeInstanceOf<GplayServiceUnavailableException>()
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `billing unavailable after a dismissed service dialog isn't shown again by a quiet retry`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        // Both open the same dialog.
        val billing = FakePlayBilling(TestEntitlement.freeView().copy(entitlement = Entitlement.Free(FreeBasis.Unavailable))).apply {
            offersAnswer = {
                if (offersCalls == 1) {
                    OffersResult.Failed(BillingFailure.ServiceUnavailable)
                } else {
                    OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList())
                }
            }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        errors.single().shouldBeInstanceOf<GplayServiceUnavailableException>()

        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 2
        errors shouldHaveSize 1
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `a resume right after Retry keeps Retry's new episode`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.retrySkuQuery()
        vm.onResume()
        advanceUntilIdle()

        billing.offersCalls shouldBe 2
        errors shouldHaveSize 2
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `a resume doesn't restart a lookup that is still running`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val second = CompletableDeferred<OffersResult>()
        val billing = FakePlayBilling().apply {
            offersAnswer = {
                if (offersCalls == 1) OffersResult.Failed(BillingFailure.ServiceUnavailable) else second.await()
            }
        }
        val vm = buildVm(billing)

        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        vm.onResume()
        advanceUntilIdle()
        billing.offersCalls shouldBe 2

        vm.onResume()
        vm.onResume()
        advanceUntilIdle()
        billing.offersCalls shouldBe 2

        second.complete(OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList()))
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().iapPrice shouldBe iapOffer.formattedPrice

        // A clean answer leaves nothing to retry.
        vm.onResume()
        advanceUntilIdle()
        billing.offersCalls shouldBe 2
        stateCollector.cancel()
    }

    @Test
    fun `onResume retries an owner's failed price lookup without leaving the ownership view`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val broken = BillingFailure.Internal(6, "IAP details broken")
        val second = CompletableDeferred<OffersResult>()
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = {
                if (offersCalls == 1) OffersResult.Loaded(listOf(subOffer), emptyList(), broken) else second.await()
            }
        }
        val vm = buildVm(billing, manage = true)

        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().iapPrice shouldBe null

        vm.onResume()
        advanceUntilIdle()

        // While Play is asked again, the screen keeps the price it has.
        billing.offersCalls shouldBe 2
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().subscriptionPrice shouldBe subOffer.formattedPrice

        second.complete(OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList()))
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().iapPrice shouldBe iapOffer.formattedPrice
        stateCollector.cancel()
    }

    @Test
    fun `a failure withheld from an owner is looked up again, not shown, once Pro ends`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = {
                if (offersCalls == 1) {
                    OffersResult.Failed(BillingFailure.Unavailable)
                } else {
                    OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList())
                }
            }
        }
        val vm = buildVm(billing, manage = true)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val states = mutableListOf<UpgradeUiState>()
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { states.add(it) } }
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        errors.shouldBeEmpty()
        states.clear()

        // The subscription paused: the user is free again and now needs the prices.
        billing.viewState.value = TestEntitlement.freeView().copy(everProAtMs = 1234L)
        advanceUntilIdle()

        errors.shouldBeEmpty()
        billing.offersCalls shouldBe 2
        states.none { it is UpgradeUiState.Unavailable }.shouldBeTrue()
        val loaded = vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        loaded.iapPrice shouldBe iapOffer.formattedPrice
        loaded.subscriptionPrice shouldBe subOffer.formattedPrice
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `a half-failed lookup withheld from an owner is looked up again once Pro ends`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val broken = BillingFailure.Internal(6, "IAP details broken")
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = {
                if (offersCalls == 1) {
                    OffersResult.Loaded(listOf(subOffer), emptyList(), broken)
                } else {
                    OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList())
                }
            }
        }
        val vm = buildVm(billing, manage = true)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        billing.viewState.value = TestEntitlement.freeView().copy(everProAtMs = 1234L)
        advanceUntilIdle()

        errors.shouldBeEmpty()
        billing.offersCalls shouldBe 2
        val loaded = vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        loaded.iapPrice shouldBe iapOffer.formattedPrice
        loaded.subscriptionPrice shouldBe subOffer.formattedPrice
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `Pro ending while a resume lookup runs waits for that lookup`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val second = CompletableDeferred<OffersResult>()
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = {
                if (offersCalls == 1) OffersResult.Failed(BillingFailure.ServiceUnavailable) else second.await()
            }
        }
        val vm = buildVm(billing, manage = true)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        vm.onResume()
        advanceUntilIdle()
        billing.offersCalls shouldBe 2

        billing.viewState.value = TestEntitlement.freeView()
        advanceUntilIdle()
        vm.onResume()
        advanceUntilIdle()

        vm.state.value shouldBe UpgradeUiState.Loading
        errors.shouldBeEmpty()
        billing.offersCalls shouldBe 2

        second.complete(OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList()))
        advanceUntilIdle()

        errors.shouldBeEmpty()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>().iapPrice shouldBe iapOffer.formattedPrice
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `a failure withheld from an owner that persists after Pro ends is shown once`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        // Different failures, so the test can tell the fresh answer's error from the withheld one.
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = {
                if (offersCalls == 1) {
                    OffersResult.Failed(BillingFailure.Network)
                } else {
                    OffersResult.Failed(BillingFailure.ServiceUnavailable)
                }
            }
        }
        val vm = buildVm(billing, manage = true)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        errors.shouldBeEmpty()

        billing.viewState.value = TestEntitlement.freeView()
        advanceUntilIdle()

        billing.offersCalls shouldBe 2
        errors.single().shouldBeInstanceOf<GplayServiceUnavailableException>()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `both product types unavailable surfaces the merchandising error, not a connectivity one`() = runTest2(
        context = testDispatcher,
    ) {
        // Play answered OK and simply has no sellable offer here (region, account eligibility,
        // pulled product). Reporting that as "can't connect to Google Play" tells the user to
        // clear Play's cache and reboot, which cannot help.
        val billing = FakePlayBilling().apply {
            offersAnswer = {
                OffersResult.Loaded(emptyList(), listOf(ButlerProducts.IAP, ButlerProducts.SUBSCRIPTION))
            }
        }
        val vm = buildVm(billing)

        val unavailableState = async { vm.state.first { it is UpgradeUiState.Unavailable } }
        val forwardedError = async { vm.errorEvents.first() }
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<OfferUnavailableBillingException>()
        val state = unavailableState.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        state.error.shouldBeInstanceOf<OfferUnavailableBillingException>()
    }

    @Test
    fun `a mixed failure keeps the conservative connectivity error`() = runTest2(
        context = testDispatcher,
    ) {
        // One product type failed for a non-merchandising reason: a real Play problem can't be
        // ruled out, so the conservative "can't reach Play" copy stays.
        val billing = FakePlayBilling().apply {
            offersAnswer = {
                OffersResult.Loaded(
                    offers = emptyList(),
                    unavailable = listOf(ButlerProducts.IAP, ButlerProducts.SUBSCRIPTION),
                    failure = BillingFailure.ServiceUnavailable,
                )
            }
        }
        val vm = buildVm(billing)

        val unavailableState = async { vm.state.first { it is UpgradeUiState.Unavailable } }
        val forwardedError = async { vm.errorEvents.first() }
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<GplayServiceUnavailableException>()
        val state = unavailableState.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        state.error.shouldBeInstanceOf<GplayServiceUnavailableException>()
    }

    @Test
    fun `a connectivity failure on both product types stays a connectivity error`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val unavailableState = async { vm.state.first { it is UpgradeUiState.Unavailable } }
        val forwardedError = async { vm.errorEvents.first() }
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<GplayServiceUnavailableException>()
        val state = unavailableState.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()
        state.error.shouldBeInstanceOf<GplayServiceUnavailableException>()
    }

    @Test
    fun `a single failed product type keeps the screen loaded and surfaces the error once`() = runTest2(
        context = testDispatcher,
    ) {
        val broken = BillingFailure.Internal(6, "IAP details broken")
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Loaded(listOf(subOffer), listOf(ButlerProducts.IAP), broken) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val loaded = async { vm.state.first { it is UpgradeUiState.Loaded } }
        advanceUntilIdle()

        // The working product type is still offered; only the failure is reported.
        loaded.await().shouldBeInstanceOf<UpgradeUiState.Loaded>().subscriptionPrice shouldBe subOffer.formattedPrice

        // Recombinations of the same episode don't repeat it.
        billing.busyState.value = BusyState.Restoring(ButlerProducts.IAP)
        advanceUntilIdle()
        billing.busyState.value = BusyState.Idle
        advanceUntilIdle()

        val error = errors.single().shouldBeInstanceOf<InternalBillingException>()
        error.cause.shouldBeInstanceOf<BillingFailureException>().failure shouldBe broken
        errorCollector.cancel()
    }

    @Test
    fun `a full failure is reported once per episode and a retry starts a new one`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()
        errors shouldHaveSize 1

        billing.busyState.value = BusyState.Restoring(ButlerProducts.IAP)
        advanceUntilIdle()
        billing.busyState.value = BusyState.Idle
        advanceUntilIdle()
        errors shouldHaveSize 1

        vm.retrySkuQuery()
        advanceUntilIdle()
        errors shouldHaveSize 2
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `the library's already-owned restore folds into the busy op`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)

        val idle = async {
            vm.state.first { it is UpgradeUiState.Loaded } as UpgradeUiState.Loaded
        }
        advanceUntilIdle()
        idle.await().busy shouldBe null

        // The invisible already-owned recovery must pause the entitlement actions like a manual
        // restore does -- the user can't be allowed to race it with a buy or another restore.
        billing.busyState.value = BusyState.Restoring(ButlerProducts.SUBSCRIPTION)
        val busy = async {
            vm.state.first { it is UpgradeUiState.Loaded && it.busy != null }
        }
        advanceUntilIdle()
        (busy.await() as UpgradeUiState.Loaded).busy shouldBe BusyOp.RESTORE
    }

    @Test
    fun `a sheet ending already-owned disables both buy buttons until the silent restore finishes`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList()) }
        }
        val vm = buildVm(billing)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val events = mutableListOf<UpgradeEvents>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        // The sheet ends with "already owned", and busy reports the silent lookup that follows.
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.AlreadyOwned))
        billing.busyState.value = BusyState.Restoring(ButlerProducts.IAP)
        advanceUntilIdle()

        (vm.state.value as UpgradeUiState.Loaded).apply {
            busy shouldBe BusyOp.RESTORE
            iapEnabled shouldBe false
            subscriptionEnabled shouldBe false
        }
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        billing.launches shouldBe listOf<Pair<ProProduct, Offer?>>(ButlerProducts.IAP to null)

        billing.busyState.value = BusyState.Idle
        advanceUntilIdle()

        (vm.state.value as UpgradeUiState.Loaded).apply {
            busy shouldBe null
            iapEnabled shouldBe true
            subscriptionEnabled shouldBe true
        }
        errors.shouldBeEmpty()
        events.shouldBeEmpty()
        collector.cancel()
        errorCollector.cancel()
        eventCollector.cancel()
    }

    @Test
    fun `a launch running elsewhere shows as the busy op of its product`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        billing.busyState.value = BusyState.Launching(ButlerProducts.IAP)
        advanceUntilIdle()
        (vm.state.value as UpgradeUiState.Loaded).busy shouldBe BusyOp.IAP

        billing.busyState.value = BusyState.Launching(ButlerProducts.SUBSCRIPTION)
        advanceUntilIdle()
        (vm.state.value as UpgradeUiState.Loaded).busy shouldBe BusyOp.SUBSCRIPTION
        collector.cancel()
    }

    @Test
    fun `opening the screen asks the library to re-check Play`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()

        buildVm(billing)

        billing.revalidations shouldBe 1
    }

    private val iapOffer = ProductOffer(ButlerProducts.IAP, null, "€9.99", null, freeTrial = false)
    private val subOffer = ProductOffer(
        ButlerProducts.SUBSCRIPTION,
        ButlerProducts.SUB_BASE_OFFER,
        "€1.99",
        "P1M",
        freeTrial = false,
    )

    private fun TestScope.buildVm(
        billing: FakePlayBilling = FakePlayBilling(),
        webpageTool: WebpageTool = mockk(relaxed = true),
        // Butler binds the route through assisted injection instead of a SavedStateHandle.
        manage: Boolean = false,
        relay: PurchaseOutcomeRelay = PurchaseOutcomeRelay(backgroundScope, billing),
    ): UpgradeViewModel = UpgradeViewModel(
        manage = manage,
        dispatcherProvider = TestDispatcherProvider(testDispatcher),
        billing = billing,
        outcomeRelay = relay,
        webpageTool = webpageTool,
    )

    private fun owned(product: ProProduct, autoRenewing: Boolean = false) = OwnedPurchase(
        productIds = listOf(product.id),
        product = product,
        purchaseTimeMs = 1234L,
        autoRenewing = autoRenewing,
        acknowledged = true,
    )

    private fun proInfo(vararg purchases: OwnedPurchase) = EntitlementView(
        entitlement = Entitlement.Pro(ProBasis.Confirmed(purchases.flatMap { it.productIds })),
        settled = true,
        historyKnown = true,
        owned = purchases.toList(),
        upgradedAtMs = 1234L,
        source = Source.PLAY,
    )

    // Pro from the grace window alone: no purchase in Play's current answer.
    private fun graceInfo(graceHintSinceMs: Long? = null) = EntitlementView(
        entitlement = Entitlement.Pro(ProBasis.Grace(untilMs = Long.MAX_VALUE)),
        settled = true,
        historyKnown = true,
        graceHintSinceMs = graceHintSinceMs,
        source = Source.PLAY,
    )

    // Play is still processing a payment: nothing owned, nothing granted.
    private fun pendingInfo(product: ProProduct = ButlerProducts.IAP) = TestEntitlement.freeView().copy(
        pending = listOf(PendingPayment(listOf(product.id), product)),
    )

    private fun FakePlayBilling.blockedBy(check: PurchaseCheck) = apply {
        launchAnswer = { _, _ -> LaunchResult.Blocked(check) }
    }

    @Test
    fun `restore that finds a purchase emits RestoreSucceeded`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.Restored(proInfo(owned(ButlerProducts.IAP))) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreSucceeded
    }

    @Test
    fun `restore results are held back until the minimum visible duration`() = runTest2(context = testDispatcher) {
        // The library answers instantly here — the user must still see the check "run": the result
        // event may only surface once RESTORE_MIN_VISIBLE_MS elapsed.
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.Restored(proInfo(owned(ButlerProducts.IAP))) }
        }
        val vm = buildVm(billing)

        val received = mutableListOf<UpgradeEvents>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { received.add(it) } }

        vm.restorePurchase()
        testScheduler.advanceTimeBy(UpgradeViewModel.RESTORE_MIN_VISIBLE_MS - 100)
        testScheduler.runCurrent()
        received.shouldBeEmpty()

        testScheduler.advanceTimeBy(200)
        testScheduler.runCurrent()
        received shouldBe listOf<UpgradeEvents>(UpgradeEvents.RestoreSucceeded)
        collector.cancel()
    }

    @Test
    fun `restore with no purchase emits RestoreFailed`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.NothingFound(TestEntitlement.freeView()) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreFailed
    }

    @Test
    fun `a restore Play failed for a free user shows the classified error, not the timeout dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                RestoreResult.Inconclusive(TestEntitlement.freeView(), BillingFailure.Network, partial = false)
            }
        }
        val vm = buildVm(billing)

        val events = mutableListOf<UpgradeEvents>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val forwardedError = async { vm.errorEvents.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<NetworkBillingException>()
        events.shouldBeEmpty()
        eventCollector.cancel()
    }

    @Test
    fun `a half-answered restore for a free user emits RestoreInconclusive, not the failed half's error`() = runTest2(
        context = testDispatcher,
    ) {
        // One product type answered without a purchase, the other failed: ownership is still unknown.
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                RestoreResult.Inconclusive(TestEntitlement.freeView(), BillingFailure.Network, partial = true)
            }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreInconclusive
        errors.shouldBeEmpty()
        errorCollector.cancel()
    }

    @Test
    fun `a restore that timed out for a free user emits RestoreInconclusive`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.Inconclusive(TestEntitlement.freeView(), BillingFailure.Timeout) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreInconclusive
    }

    @Test
    fun `a restore Play can't run for an owner in grace stays inconclusive`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(graceInfo()).apply {
            restoreAnswer = { RestoreResult.Inconclusive(graceInfo(), BillingFailure.Unavailable) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreInconclusive
        errors.filterIsInstance<GplayBillingUnavailableException>().shouldBeEmpty()
        errorCollector.cancel()
    }

    @Test
    fun `restore that finds a pending payment emits PurchasePending`() = runTest2(context = testDispatcher) {
        // Play answered and DID find the purchase — it just isn't paid for yet. RestoreFailed would
        // send this user through account troubleshooting and support for something that resolves
        // itself.
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.PaymentPending(pendingInfo()) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchasePending
    }

    @Test
    fun `restore that times out emits RestoreInconclusive not RestoreFailed`() = runTest2(context = testDispatcher) {
        // A timeout proves nothing about ownership: the budget also covers connecting. RestoreFailed
        // would assert a completed check and steer the user toward the multi-account explanation
        // for what may just be a slow Play.
        var budget: Long? = null
        val billing = FakePlayBilling().apply {
            restoreAnswer = { timeoutMs ->
                budget = timeoutMs
                RestoreResult.Inconclusive(graceInfo(), BillingFailure.Timeout)
            }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreInconclusive
        budget shouldBe 15_000L
    }

    @Test
    fun `a Play error absorbed by grace emits RestoreInconclusive not RestoreFailed`() = runTest2(
        context = testDispatcher,
    ) {
        // Same non-answer as a timeout, and the affected user is by definition a recent owner --
        // exactly who must not be told Play was checked and had nothing.
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.Inconclusive(graceInfo(), BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreInconclusive
    }

    @Test
    fun `restore that errors forwards the error instead of RestoreFailed`() = runTest2(context = testDispatcher) {
        val boom = IllegalStateException("Play unavailable")
        val billing = FakePlayBilling().apply {
            restoreAnswer = { throw boom }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        forwardedError.await() shouldBe boom
    }

    @Test
    fun `a restore that throws still releases the action slot`() = runTest2(context = testDispatcher) {
        var restores = 0
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                restores++
                if (restores == 1) throw IllegalStateException("Play unavailable")
                RestoreResult.NothingFound(TestEntitlement.freeView())
            }
        }
        val vm = buildVm(billing)

        vm.restorePurchase()
        advanceUntilIdle()
        vm.restorePurchase()
        advanceUntilIdle()

        restores shouldBe 2
    }

    @Test
    fun `previously-pro on this device flows into the loaded banner flag`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(TestEntitlement.freeView().copy(everProAtMs = 1234L))
        val vm = buildVm(billing)

        val loaded = async {
            vm.state.first { it is UpgradeUiState.Loaded } as UpgradeUiState.Loaded
        }
        advanceUntilIdle()

        loaded.await().wasPreviouslyPro shouldBe true
    }

    @Test
    fun `banner flag stays off while grace still keeps the user pro`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(graceInfo().copy(everProAtMs = 1234L))
        val vm = buildVm(billing)

        val loaded = async {
            vm.state.first { it is UpgradeUiState.Loaded } as UpgradeUiState.Loaded
        }
        advanceUntilIdle()

        loaded.await().wasPreviouslyPro shouldBe false
    }

    @Test
    fun `restore is single-flight, taps during a running restore are ignored`() = runTest2(context = testDispatcher) {
        var restores = 0
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                restores++
                delay(5_000)
                RestoreResult.Inconclusive(graceInfo(), BillingFailure.Timeout)
            }
        }
        val vm = buildVm(billing)

        vm.restorePurchase()
        vm.restorePurchase()
        vm.restorePurchase()
        advanceUntilIdle()

        restores shouldBe 1
    }

    @Test
    fun `a finished restore allows a new attempt`() = runTest2(context = testDispatcher) {
        var restores = 0
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                restores++
                RestoreResult.NothingFound(TestEntitlement.freeView())
            }
        }
        val vm = buildVm(billing)

        vm.restorePurchase()
        advanceUntilIdle()
        vm.restorePurchase()
        advanceUntilIdle()

        restores shouldBe 2
    }

    @Test
    fun `acquisition route bounces a pro user out of the screen`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true)))
        val navEvents = mutableListOf<NavEvent>()
        val vm = buildVm(billing, manage = false)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.navEvents.collect { navEvents.add(it) } }

        advanceUntilIdle()

        navEvents shouldBe listOf(NavEvent.Up)
        collector.cancel()
    }

    @Test
    fun `acquisition route closes once the user becomes pro`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val navEvents = mutableListOf<NavEvent>()
        val vm = buildVm(billing, manage = false)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.navEvents.collect { navEvents.add(it) } }

        advanceUntilIdle()
        navEvents.shouldBeEmpty()

        billing.viewState.value = proInfo(owned(ButlerProducts.IAP))
        advanceUntilIdle()

        navEvents shouldBe listOf(NavEvent.Up)
        collector.cancel()
    }

    @Test
    fun `manage route keeps a pro user on the screen`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true)))
        val navEvents = mutableListOf<NavEvent>()
        val vm = buildVm(billing, manage = true)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.navEvents.collect { navEvents.add(it) } }

        advanceUntilIdle()

        navEvents.shouldBeEmpty()
        collector.cancel()
    }

    @Test
    fun `iap purchase blocked by a renewing subscription shows the still-renewing dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.RenewingSubscription)
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.SubscriptionStillRenewing
        billing.launches shouldBe listOf<Pair<ProProduct, Offer?>>(ButlerProducts.IAP to null)
    }

    @Test
    fun `a clear check opens the one-time purchase sheet without any dialog`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)

        val events = mutableListOf<UpgradeEvents>()
        val errors = mutableListOf<Throwable>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldBe listOf<Pair<ProProduct, Offer?>>(ButlerProducts.IAP to null)
        events.shouldBeEmpty()
        errors.shouldBeEmpty()
        eventCollector.cancel()
        errorCollector.cancel()
    }

    @Test
    fun `the subscription paths launch with their own offer`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        vm.onGoSubscriptionTrial(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldBe listOf(
            ButlerProducts.SUBSCRIPTION to ButlerProducts.SUB_BASE_OFFER,
            ButlerProducts.SUBSCRIPTION to ButlerProducts.SUB_TRIAL_OFFER,
        )
    }

    @Test
    fun `a check that couldn't reach Play forwards the classified error`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.CouldNotVerify(BillingFailure.ServiceUnavailable))
        val vm = buildVm(billing)

        val events = mutableListOf<UpgradeEvents>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        val error = forwardedError.await().shouldBeInstanceOf<GplayServiceUnavailableException>()
        error.cause.shouldBeInstanceOf<BillingFailureException>().failure shouldBe BillingFailure.ServiceUnavailable
        events.shouldBeEmpty()
        eventCollector.cancel()
    }

    @Test
    fun `a check that timed out blocks the purchase with a check-failed event`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.CouldNotVerify(BillingFailure.Timeout))
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val event = async { vm.events.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchaseCheckFailed
        errors.shouldBeEmpty()
        errorCollector.cancel()
    }

    @Test
    fun `a subscription check that timed out shows the check-failed event too`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.CouldNotVerify(BillingFailure.Timeout))
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchaseCheckFailed
    }

    @Test
    fun `a pending payment blocking the one-time purchase shows the pending dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.PaymentPending)
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchasePending
    }

    @Test
    fun `a pending payment blocking the subscription purchase shows the pending dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.PaymentPending)
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoSubscriptionTrial(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchasePending
    }

    @Test
    fun `a subscription purchase blocked by an owned upgrade explains it with the restore toast`() = runTest2(
        context = testDispatcher,
    ) {
        // The screen can be stale (the one-time purchase was made on another device): the fresh
        // check found the ownership, the screen re-renders to it, and the toast says why nothing
        // launched.
        val owner = proInfo(owned(ButlerProducts.IAP))
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.AlreadyPro(owner))
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreSucceeded
    }

    @Test
    fun `a subscription purchase blocked by a renewing subscription shows the still-renewing dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().blockedBy(PurchaseCheck.RenewingSubscription)
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.SubscriptionStillRenewing
    }

    @Test
    fun `a pending-purchase launch failure surfaces as the pending dialog`() = runTest2(context = testDispatcher) {
        // Play can only report this at launch time (the check saw a clean state moments earlier):
        // the already-owned error dialog with its restore tips would be the wrong advice.
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> LaunchResult.AlreadyOwnedPending }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.PurchasePending
    }

    @Test
    fun `an already-owned launch the restore couldn't reconcile shows the already-owned dialog`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> LaunchResult.AlreadyOwnedUnreconciled(BillingFailure.OwnershipMismatch) }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        val error = forwardedError.await().shouldBeInstanceOf<ItemAlreadyOwnedBillingException>()
        error.cause.shouldBeInstanceOf<BillingFailureException>().failure shouldBe BillingFailure.OwnershipMismatch
    }

    @Test
    fun `a failed launch forwards its classified error`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> LaunchResult.Failed(BillingFailure.Unavailable) }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<GplayBillingUnavailableException>()
    }

    @Test
    fun `quiet launch results say nothing`() = runTest2(context = testDispatcher) {
        val results = ArrayDeque(
            listOf(
                LaunchResult.Cancelled,
                LaunchResult.AlreadyBusy,
                LaunchResult.AlreadyOwnedRestored(proInfo(owned(ButlerProducts.IAP))),
            ),
        )
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> results.removeFirst() }
        }
        val vm = buildVm(billing)

        val events = mutableListOf<UpgradeEvents>()
        val errors = mutableListOf<Throwable>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        repeat(3) {
            vm.onGoIap(mockk<Activity>(relaxed = true))
            advanceUntilIdle()
        }

        billing.launches shouldHaveSize 3
        events.shouldBeEmpty()
        errors.shouldBeEmpty()
        eventCollector.cancel()
        errorCollector.cancel()
    }

    @Test
    fun `iap taps are single-flight while a verification is running`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().withSlowLaunch()
        val vm = buildVm(billing)

        vm.onGoIap(mockk<Activity>(relaxed = true))
        vm.onGoIap(mockk<Activity>(relaxed = true))
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldBe listOf<Pair<ProProduct, Offer?>>(ButlerProducts.IAP to null)
    }

    // A launch that takes a while to resolve: the guard has to cover the whole tap-to-sheet window,
    // so every arbiter test needs a launch that is actually in flight.
    private fun FakePlayBilling.withSlowLaunch(durationMs: Long = 5_000L) = apply {
        launchAnswer = { _, _ ->
            delay(durationMs)
            LaunchResult.SheetShown(1L)
        }
    }

    @Test
    fun `subscription taps are single-flight`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().withSlowLaunch()
        val vm = buildVm(billing)

        // The old fire-and-forget path had no guard at all: every tap opened another Play sheet.
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        vm.onGoSubscriptionTrial(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldBe listOf(ButlerProducts.SUBSCRIPTION to ButlerProducts.SUB_BASE_OFFER)
    }

    @Test
    fun `a running subscription launch blocks the iap and restore actions`() = runTest2(context = testDispatcher) {
        var restores = 0
        val billing = FakePlayBilling().withSlowLaunch().apply {
            restoreAnswer = {
                restores++
                RestoreResult.NothingFound(TestEntitlement.freeView())
            }
        }
        val vm = buildVm(billing)

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        testScheduler.advanceTimeBy(1_000) // launch in flight
        testScheduler.runCurrent()
        vm.onGoIap(mockk<Activity>(relaxed = true))
        vm.restorePurchase()
        advanceUntilIdle()

        // One arbiter for all three: the purchase and the restore would otherwise run concurrent
        // Play operations against the same account state.
        restores shouldBe 0
        billing.launches shouldBe listOf(ButlerProducts.SUBSCRIPTION to ButlerProducts.SUB_BASE_OFFER)
    }

    @Test
    fun `a running restore blocks the purchase actions`() = runTest2(context = testDispatcher) {
        var restores = 0
        val billing = FakePlayBilling().apply {
            restoreAnswer = {
                restores++
                delay(5_000)
                RestoreResult.NothingFound(TestEntitlement.freeView())
            }
        }
        val vm = buildVm(billing)

        vm.restorePurchase()
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        restores shouldBe 1
        billing.launches.shouldBeEmpty()
    }

    @Test
    fun `the arbiter is released once the launch resolved`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().withSlowLaunch()
        val vm = buildVm(billing)

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldHaveSize 2
    }

    @Test
    fun `a launch that throws still releases the arbiter`() = runTest2(context = testDispatcher) {
        val boom = IllegalStateException("launch broke")
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ ->
                if (launches.size == 1) throw boom
                LaunchResult.SheetShown(1L)
            }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        forwardedError.await() shouldBe boom

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldHaveSize 2
    }

    @Test
    fun `a running subscription launch is exposed as the busy op`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().withSlowLaunch()
        val vm = buildVm(billing)

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        (vm.state.value as UpgradeUiState.Loaded).busy shouldBe BusyOp.SUBSCRIPTION

        advanceUntilIdle()
        (vm.state.value as UpgradeUiState.Loaded).busy shouldBe null
        collector.cancel()
    }

    @Test
    fun `a launch from another ViewModel instance blocks this one`() = runTest2(context = testDispatcher) {
        // The launch runs on the library's scope and outlives the ViewModel that started it, so
        // after a rotation the fresh ViewModel must not start a second one.
        var restores = 0
        val billing = FakePlayBilling().apply {
            busyState.value = BusyState.Launching(ButlerProducts.SUBSCRIPTION)
            restoreAnswer = {
                restores++
                RestoreResult.NothingFound(TestEntitlement.freeView())
            }
        }
        val vm = buildVm(billing)

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        vm.restorePurchase()
        advanceUntilIdle()

        billing.launches.shouldBeEmpty()
        restores shouldBe 0

        // Once the foreign launch resolved, this ViewModel works normally again.
        billing.busyState.value = BusyState.Idle
        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()

        billing.launches shouldHaveSize 1
    }

    // The relay collects on the background scope, which advanceUntilIdle() doesn't wait for.
    private fun TestScope.deliver(billing: FakePlayBilling, outcome: PurchaseOutcome) {
        billing.outcomes.trySend(outcome)
        runCurrent()
        advanceUntilIdle()
    }

    @Test
    fun `a sheet of this screen that failed surfaces its error`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> LaunchResult.SheetShown(7L) }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(7L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))

        forwardedError.await().shouldBeInstanceOf<NetworkBillingException>()
    }

    @Test
    fun `an outcome without a launch id isn't the sheet this screen has open`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(null, PurchaseOutcome.Kind.Failed(BillingFailure.Internal(6, "stray"))))
        errors.shouldBeEmpty()

        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))
        errors.single().shouldBeInstanceOf<NetworkBillingException>()
        errorCollector.cancel()
    }

    @Test
    fun `a stray outcome without a launch id during the purchase check doesn't end that purchase`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ ->
                delay(1_000)
                LaunchResult.SheetShown(7L)
            }
        }
        val vm = buildVm(billing)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        testScheduler.advanceTimeBy(500) // the check is running
        testScheduler.runCurrent()
        deliver(billing, PurchaseOutcome(null, PurchaseOutcome.Kind.Failed(BillingFailure.Internal(6, "stray"))))
        errors.shouldBeEmpty()

        // The sheet opens after all, and its own failure still reaches the screen.
        deliver(billing, PurchaseOutcome(7L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))
        errors.single().shouldBeInstanceOf<NetworkBillingException>()
        errorCollector.cancel()
    }

    @Test
    fun `a cancelled or already-owned sheet says nothing`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val relay = PurchaseOutcomeRelay(backgroundScope, billing)
        val vm = buildVm(billing, relay = relay)

        val events = mutableListOf<UpgradeEvents>()
        val errors = mutableListOf<Throwable>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.Cancelled))
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.AlreadyOwned))

        events.shouldBeEmpty()
        errors.shouldBeEmpty()
        // Both were claimed by the screen, not left for another one.
        unclaimed(relay, launchId = 1L).shouldBeEmpty()
        eventCollector.cancel()
        errorCollector.cancel()
    }

    @Test
    fun `a declined payment says nothing, Play already showed its own sheet`(): Unit = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val relay = PurchaseOutcomeRelay(backgroundScope, billing)
        val vm = buildVm(billing, relay = relay)

        val events = mutableListOf<UpgradeEvents>()
        val errors = mutableListOf<Throwable>()
        val eventCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.events.collect { events.add(it) } }
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoSubscription(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.PaymentDeclined))

        events.shouldBeEmpty()
        errors.shouldBeEmpty()
        // Claimed by the screen, not left for another one.
        unclaimed(relay, launchId = 1L).shouldBeEmpty()
        eventCollector.cancel()
        errorCollector.cancel()
    }

    // What is still held for [launchId], claimed here on behalf of nobody in particular.
    private fun TestScope.unclaimed(relay: PurchaseOutcomeRelay, launchId: Long): List<PurchaseOutcome> {
        val held = mutableListOf<PurchaseOutcome>()
        val collector = backgroundScope.launch { relay.claim(launchId).collect { held += it } }
        runCurrent()
        collector.cancel()
        return held
    }

    @Test
    fun `an outcome of a sheet this screen didn't open is left for its owner`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val relay = PurchaseOutcomeRelay(backgroundScope, billing)
        val vm = buildVm(billing, relay = relay)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        // No purchase running here: an outcome without a launch id is nobody's, and a later launch doesn't
        // inherit it.
        val unnamed = PurchaseOutcome(null, PurchaseOutcome.Kind.Failed(BillingFailure.Network))
        deliver(billing, unnamed)
        errors.shouldBeEmpty()

        // A sheet open here doesn't make another launch's outcome its own.
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        errors.shouldBeEmpty()
        val foreign = PurchaseOutcome(2L, PurchaseOutcome.Kind.Failed(BillingFailure.Network))
        deliver(billing, foreign)
        errors.shouldBeEmpty()
        unclaimed(relay, launchId = 2L) shouldBe listOf(foreign)

        // The sheet's own outcome still reaches it.
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))
        errors.single().shouldBeInstanceOf<NetworkBillingException>()
        errorCollector.cancel()
    }

    @Test
    fun `subscription owner gets ownership state even when product details fail`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.Internal(6, "No details available")) }
        }
        val vm = buildVm(billing)

        val loaded = async {
            vm.state.first { it is UpgradeUiState.Loaded } as UpgradeUiState.Loaded
        }
        advanceUntilIdle()

        val ownership = loaded.await().ownership
        ownership.hasIap shouldBe false
        ownership.subscription.shouldNotBeNull().isAutoRenewing.shouldBeTrue()
    }

    @Test
    fun `successful queries never render from an unsettled view`() = runTest2(
        context = testDispatcher,
    ) {
        // The adversarial order behind the old flash: the offers finish BEFORE Play's answer on
        // the entitlement propagates. The screen must hold at Loading instead of rendering
        // acquisition UI from the pre-answer view, even though the offers are done.
        val billing = FakePlayBilling(TestEntitlement.loadingView())
        val vm = buildVm(billing)

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }

        testScheduler.advanceTimeBy(1_000)
        vm.state.value shouldBe UpgradeUiState.Loading

        // The settled view arrives (here: reconciled ownership) -> rendering proceeds.
        billing.viewState.value = proInfo(owned(ButlerProducts.SUBSCRIPTION))
        advanceUntilIdle()
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        collector.cancel()
    }

    @Test
    fun `two failed queries resolve to unavailable without waiting for settled`() = runTest2(
        context = testDispatcher,
    ) {
        // Carve-out: a failed offers query is itself a definitive can't-reach-Play outcome, so
        // the Unavailable card keeps the query's bound instead of also waiting for the
        // entitlement's failure signal.
        val billing = FakePlayBilling(TestEntitlement.loadingView()).apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val unavailable = async { vm.state.first { it is UpgradeUiState.Unavailable } }
        advanceUntilIdle()

        unavailable.await().shouldBeInstanceOf<UpgradeUiState.Unavailable>()
    }

    @Test
    fun `settled owner renders ownership while queries are still pending`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION))).apply {
            offersAnswer = {
                delay(60_000) // effectively never within this test
                OffersResult.Loaded(emptyList(), emptyList())
            }
        }
        val vm = buildVm(billing)

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }

        testScheduler.advanceTimeBy(1_000)
        // Owners don't depend on offer prices: status renders immediately, never acquisition.
        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        collector.cancel()
    }

    @Test
    fun `manage subscription opens the play management page for our sub`() = runTest2(context = testDispatcher) {
        val webpageTool = mockk<WebpageTool>(relaxed = true)
        val vm = buildVm(webpageTool = webpageTool)

        vm.onManageSubscription()

        verify { webpageTool.open(UpgradeViewModel.PLAY_SUBSCRIPTION_SITE) }
        UpgradeViewModel.PLAY_SUBSCRIPTION_SITE shouldContain "sku=${ButlerProducts.SUBSCRIPTION.id}"
        UpgradeViewModel.PLAY_SUBSCRIPTION_SITE shouldContain "package="
    }

    @Test
    fun `contact support navigates to the guided support form`() = runTest2(context = testDispatcher) {
        val vm = buildVm()

        val navEvents = mutableListOf<NavEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.navEvents.collect { navEvents.add(it) } }

        vm.onContactSupport()
        advanceUntilIdle()

        navEvents shouldBe listOf(NavEvent.GoTo(DestinationSettingsContactForm))
        collector.cancel()
    }

    private suspend fun awaitLoaded(vm: UpgradeViewModel): UpgradeUiState.Loaded =
        vm.state.first { it is UpgradeUiState.Loaded } as UpgradeUiState.Loaded

    @Test
    fun `grace-only pro gets a quiet hint without diagnostics`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(graceInfo())
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        val grace = loaded.await().grace
        grace.shouldNotBeNull().showDiagnostics shouldBe false
    }

    @Test
    fun `young grace episode keeps diagnostics hidden`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(graceInfo(System.currentTimeMillis() - 1.hours.inWholeMilliseconds))
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        loaded.await().grace.shouldNotBeNull().showDiagnostics shouldBe false
    }

    @Test
    fun `aged grace episode shows diagnostics`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(
            graceInfo(System.currentTimeMillis() - UpgradeViewModel.GRACE_DIAGNOSTICS_AFTER_MS - 1_000),
        )
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        loaded.await().grace.shouldNotBeNull().showDiagnostics shouldBe true
    }

    @Test
    fun `plain non-pro users get no grace hint`() = runTest2(context = testDispatcher) {
        val vm = buildVm()

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        loaded.await().grace shouldBe null
    }

    @Test
    fun `owners get no grace hint`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true)))
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        loaded.await().grace shouldBe null
    }

    @Test
    fun `grace user keeps the grace card when both detail queries fail`() = runTest2(context = testDispatcher) {
        // During an outage (exactly when grace matters) the price queries fail too — the user
        // must keep the Loaded grace presentation, not get an acquisition-style Unavailable.
        val billing = FakePlayBilling(graceInfo()).apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        loaded.await().grace.shouldNotBeNull()
    }

    @Test
    fun `grace diagnostics appear when the episode crosses the threshold`() = runTest2(context = testDispatcher) {
        val base = System.currentTimeMillis()
        // Episode is 10 virtual seconds short of the threshold.
        val billing = FakePlayBilling(graceInfo(base - UpgradeViewModel.GRACE_DIAGNOSTICS_AFTER_MS + 10_000))
        val vm = buildVm(billing)
        var fakeNow = base
        vm.clock = { fakeNow }

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }

        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        (vm.state.value as UpgradeUiState.Loaded).grace.shouldNotBeNull().showDiagnostics shouldBe false

        // Cross the boundary: wall clock moves past it, then the scheduled tick re-evaluates.
        fakeNow = base + 11_000
        advanceUntilIdle()
        (vm.state.value as UpgradeUiState.Loaded).grace.shouldNotBeNull().showDiagnostics shouldBe true
        collector.cancel()
    }

    @Test
    fun `restore that only finds grace shows the troubleshooting dialog`() = runTest2(context = testDispatcher) {
        // Grace keeps isPro=true, but Play answered without a purchase — not a restore success.
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.NothingFound(graceInfo()) }
        }
        val vm = buildVm(billing)

        val event = async { vm.events.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        event.await() shouldBe UpgradeEvents.RestoreFailed
    }

    @Test
    fun `a pending payment renders while the price queries are still running`() = runTest2(
        context = testDispatcher,
    ) {
        // Price-independent like owners and grace users: the pending card is this user's answer and
        // both offers are locked anyway, so waiting on prices would hide it behind Loading.
        val billing = FakePlayBilling(pendingInfo()).apply {
            offersAnswer = {
                delay(60_000) // effectively never within this test
                OffersResult.Loaded(emptyList(), emptyList())
            }
        }
        val vm = buildVm(billing)

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        testScheduler.advanceTimeBy(1_000)

        val loaded = vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        loaded.hasPendingPurchase shouldBe true
        collector.cancel()
    }

    @Test
    fun `a pending payment keeps its card when both price queries fail`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(pendingInfo(ButlerProducts.SUBSCRIPTION)).apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        // Not the acquisition-style Unavailable card: the pending explanation must survive a price
        // outage, exactly like the grace card does.
        loaded.await().hasPendingPurchase shouldBe true
    }

    @Test
    fun `owner with failed detail queries gets no detail error dialog`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling(proInfo(owned(ButlerProducts.SUBSCRIPTION, autoRenewing = true))).apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.Internal(6, "No details available")) }
        }
        val vm = buildVm(billing)

        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        vm.state.value.shouldBeInstanceOf<UpgradeUiState.Loaded>()
        errors.shouldBeEmpty()
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `offers render with their prices for acquisition`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Loaded(listOf(iapOffer, subOffer), emptyList()) }
        }
        val vm = buildVm(billing)

        val loaded = async { awaitLoaded(vm) }
        advanceUntilIdle()

        val state = loaded.await()
        state.iapEnabled shouldBe true
        state.iapPrice shouldBe iapOffer.formattedPrice
        state.subscriptionEnabled shouldBe true
        state.subscriptionPrice shouldBe subOffer.formattedPrice
        state.subscriptionAction shouldBe SubscriptionAction.STANDARD
    }

    @Test
    fun `an outcome that arrives before the launch returns is still this screen's`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        billing.launchAnswer = { _, _ ->
            billing.outcomes.trySend(PurchaseOutcome(7L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))
            delay(1)
            LaunchResult.SheetShown(7L)
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        runCurrent()
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<NetworkBillingException>()
    }

    @Test
    fun `a purchase from the sheet ends it, a later callback for that sheet says nothing`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling()
        val relay = PurchaseOutcomeRelay(backgroundScope, billing)
        val vm = buildVm(billing, manage = true, relay = relay)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        billing.viewState.value = proInfo(owned(ButlerProducts.IAP))
        advanceUntilIdle()

        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))

        errors.shouldBeEmpty()
        errorCollector.cancel()
    }

    @Test
    fun `a pending payment from the sheet ends it too`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling()
        val vm = buildVm(billing, manage = true)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        billing.viewState.value = pendingInfo(ButlerProducts.IAP)
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(1L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))

        errors.shouldBeEmpty()
        errorCollector.cancel()
    }

    @Test
    fun `another product's purchase changing mid-sheet doesn't end it, its failure still shows`() = runTest2(
        context = testDispatcher,
    ) {
        // A subscriber whose non-renewing subscription gets acknowledged while buying the one-time product.
        val unacked = owned(ButlerProducts.SUBSCRIPTION).copy(acknowledged = false)
        val billing = FakePlayBilling(proInfo(unacked)).apply {
            launchAnswer = { _, _ -> LaunchResult.SheetShown(3L) }
        }
        val vm = buildVm(billing, manage = true)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        billing.viewState.value = proInfo(unacked.copy(acknowledged = true))
        advanceUntilIdle()
        deliver(billing, PurchaseOutcome(3L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))

        errors.single().shouldBeInstanceOf<NetworkBillingException>()
        errorCollector.cancel()
    }

    @Test
    fun `a stray unnamed outcome before a launch isn't the new sheet's`() = runTest2(context = testDispatcher) {
        val billing = FakePlayBilling().apply {
            launchAnswer = { _, _ -> LaunchResult.SheetShown(4L) }
        }
        val vm = buildVm(billing)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }

        deliver(billing, PurchaseOutcome(null, PurchaseOutcome.Kind.Failed(BillingFailure.Internal(6, "stale"))))
        vm.onGoIap(mockk<Activity>(relaxed = true))
        advanceUntilIdle()
        errors.shouldBeEmpty()

        deliver(billing, PurchaseOutcome(4L, PurchaseOutcome.Kind.Failed(BillingFailure.Network)))
        errors.single().shouldBeInstanceOf<NetworkBillingException>()
        errorCollector.cancel()
    }

    @Test
    fun `a restore Play can't run at all shows the billing-unavailable error with its fix`() = runTest2(
        context = testDispatcher,
    ) {
        val billing = FakePlayBilling().apply {
            restoreAnswer = { RestoreResult.Inconclusive(TestEntitlement.freeView(), BillingFailure.Unavailable) }
        }
        val vm = buildVm(billing)

        val forwardedError = async { vm.errorEvents.first() }
        vm.restorePurchase()
        advanceUntilIdle()

        forwardedError.await().shouldBeInstanceOf<GplayBillingUnavailableException>()
    }

    @Test
    fun `billing unavailable for a free user is reported once, not per recombination`() = runTest2(
        context = testDispatcher,
    ) {
        val unavailable = TestEntitlement.freeView().copy(entitlement = Entitlement.Free(FreeBasis.Unavailable))
        val billing = FakePlayBilling(unavailable)
        val vm = buildVm(billing)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        billing.busyState.value = BusyState.Restoring(ButlerProducts.IAP)
        advanceUntilIdle()
        billing.busyState.value = BusyState.Idle
        advanceUntilIdle()

        errors.size shouldBe 1
        errors.single().shouldBeInstanceOf<GplayBillingUnavailableException>()
        errorCollector.cancel()
        stateCollector.cancel()
    }

    @Test
    fun `billing unavailable with a half-loaded offer list reports one error, not two`() = runTest2(
        context = testDispatcher,
    ) {
        val unavailable = TestEntitlement.freeView().copy(entitlement = Entitlement.Free(FreeBasis.Unavailable))
        val billing = FakePlayBilling(unavailable).apply {
            offersAnswer = {
                OffersResult.Loaded(listOf(iapOffer), listOf(ButlerProducts.SUBSCRIPTION), BillingFailure.Unavailable)
            }
        }
        val vm = buildVm(billing)
        val errors = mutableListOf<Throwable>()
        val errorCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.errorEvents.collect { errors.add(it) } }
        val stateCollector = launch(start = CoroutineStart.UNDISPATCHED) { vm.state.collect { } }
        advanceUntilIdle()

        errors.single().shouldBeInstanceOf<GplayBillingUnavailableException>()
        errorCollector.cancel()
        stateCollector.cancel()
    }
}
