package eu.darken.butler.upgrade.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import eu.darken.butler.R
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.upgrade.core.FakePlayBilling
import eu.darken.entitlement.play.BillingFailure
import eu.darken.entitlement.play.OffersResult
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.TestApplication
import testhelpers.coroutine.TestDispatcherProvider

/**
 * Host-level counterpart to the ViewModel's `onResume` tests: those prove the ViewModel re-queries,
 * they cannot prove the screen actually asks it to. Only a real lifecycle round-trip catches a
 * missing or mis-scoped ON_RESUME effect.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [34])
class UpgradeScreenHostTest : BaseTest() {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun teardown() {
        appScope.cancel()
    }

    private fun buildVm(billing: FakePlayBilling) = UpgradeViewModel(
        manage = false,
        dispatcherProvider = TestDispatcherProvider(),
        billing = billing,
        outcomeRelay = PurchaseOutcomeRelay(appScope, billing),
        webpageTool = mockk(relaxed = true),
    )

    @Test
    fun `a pending-purchase event puts the informational dialog on screen`() {
        // Host-level wiring: the ViewModel tests prove the event is emitted, only a real
        // composition proves it reaches a dialog (and survives as a rememberSaveable flag).
        val vm = buildVm(FakePlayBilling())

        composeRule.setContent {
            PreviewWrapper {
                UpgradeScreenHost(manage = false, vm = vm)
            }
        }
        composeRule.waitForIdle()

        vm.events.tryEmit(UpgradeEvents.PurchasePending)

        val message = composeRule.activity.getString(R.string.upgrade_screen_pending_dialog_message)
        composeRule.waitUntil {
            composeRule.onAllNodesWithText(message, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun `returning to the screen re-runs a failed offers query`() {
        val billing = FakePlayBilling().apply {
            offersAnswer = { OffersResult.Failed(BillingFailure.ServiceUnavailable) }
        }
        // The AssistedInject constructor is callable directly: hiltViewModel() has nothing to
        // resolve here, so the real ViewModel instance is passed explicitly.
        val vm = buildVm(billing)

        composeRule.setContent {
            PreviewWrapper {
                UpgradeScreenHost(manage = false, vm = vm)
            }
        }

        composeRule.waitUntil { vm.state.value is UpgradeUiState.Unavailable }
        val baseline = billing.offersCalls

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()

        composeRule.waitUntil { billing.offersCalls > baseline }
    }
}
