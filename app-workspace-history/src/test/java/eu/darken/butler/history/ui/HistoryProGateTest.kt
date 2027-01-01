package eu.darken.butler.history.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.navigation.DestinationUpgrade
import eu.darken.butler.common.navigation.NavEvent
import eu.darken.butler.workspace.core.Workspace
import eu.darken.butler.workspace.core.WorkspaceProvider
import eu.darken.butler.workspace.core.operations.Operation
import eu.darken.butler.workspace.core.operations.history.HistoryEntry
import eu.darken.butler.workspace.core.operations.history.HistoryOutcome
import eu.darken.butler.workspace.core.operations.history.HistorySettings
import eu.darken.butler.workspace.core.operations.history.OperationHistoryRepo
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.ProGate
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.coroutine.TestDispatcherProvider
import testhelpers.entitlement.TestEntitlement
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * Exporting several history entries at once is a Pro feature. The gate suspends, so it also has to
 * cope with the selection moving on while it is in flight. Deleting entries and sharing a single
 * one, from the detail sheet or the selection, are free: a free user can already erase the whole
 * history from Settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryProGateTest : BaseTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val application = context as Application
    private val completedAt = Instant.parse("2026-09-02T14:31:05Z")

    private val workspaceProvider = mockk<WorkspaceProvider>().apply {
        every { retrieve(any()) } returns flowOf(null)
    }
    private val historySettings = mockk<HistorySettings>(relaxed = true)
    private val historyRepo = mockk<OperationHistoryRepo>(relaxed = true).apply {
        every { observeCount() } returns flowOf(0)
    }

    /** Suspends every decision until [settle], like a gate still waiting for the store. */
    private class PendingProGate : ProGate {
        private val decision = MutableStateFlow<ProDecision?>(null)

        override suspend fun decide(): ProDecision = decision.filterNotNull().first()

        fun settle(pro: Boolean) {
            decision.value = TestEntitlement.decision(pro)
        }
    }

    /** Reports no changes, so a share from the sheet falls back to the attempted paths query. */
    private val entry = HistoryEntry(
        id = "entry-1",
        kind = Operation.Metadata.Kind.DELETE,
        intent = null,
        originType = HistoryEntry.OriginType.EXPLORER,
        originWorkspaceId = "ws",
        title = "Delete 2 items",
        description = "2 items in /sdcard/ButlerQA",
        summary = null,
        startedAt = completedAt - 1200.milliseconds,
        completedAt = completedAt,
        duration = 1200.milliseconds,
        outcome = HistoryOutcome.FAILED,
        errorMessage = "Permission denied",
        errorClass = null,
        affectedPathsCount = 0,
        partialErrorCount = 0,
        pathsTruncated = false,
        paths = emptyList(),
    )

    /** A second selected entry, so a partial deselection can be distinguished from a full one. */
    private val entry2 = entry.copy(id = "entry-2", title = "Delete 1 item")

    private val entry3 = entry.copy(id = "entry-3", title = "Copy 3 items")

    private val attempted = OperationHistoryRepo.AttemptedPaths(
        paths = listOf("/sdcard/ButlerQA", "/sdcard/ButlerQA/notes.txt"),
        totalCount = 2,
    )

    private fun createVM(
        proGate: ProGate,
        dispatchers: DispatcherProvider = TestDispatcherProvider(),
    ) = HistoryWorkspaceViewModel(
        id = Workspace.Id(),
        context = context,
        dispatchers = dispatchers,
        workspaceProvider = workspaceProvider,
        historyRepo = historyRepo,
        historySettings = historySettings,
        proGate = proGate,
    )

    private fun startedChooser(): Intent? = shadowOf(application).nextStartedActivity

    @Test
    fun `a free user gets the upgrade prompt instead of sharing several entries`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))

        vm.overlayState.value.proPromptOpen shouldBe true
        startedChooser() shouldBe null
    }

    @Test
    fun `a free user shares a single selected entry`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry)))

        vm.overlayState.value.proPromptOpen shouldBe false
        startedChooser()!!.action shouldBe Intent.ACTION_CHOOSER
    }

    @Test
    fun `a free user reaches the delete confirmation`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id))

        vm.onActionClick(HistoryActionBarItem.Delete(listOf(entry)))

        vm.overlayState.value.proPromptOpen shouldBe false
        vm.overlayState.value.deleteConfirmEntries shouldBe listOf(entry)
    }

    /** Nothing suspends before the confirmation is raised, so a lookup that has not answered cannot park the delete. */
    @Test
    fun `the delete confirmation is raised while the entitlement is still unknown`() {
        val vm = createVM(PendingProGate())
        vm.setSelection(setOf(entry.id))

        vm.onActionClick(HistoryActionBarItem.Delete(listOf(entry)))

        vm.overlayState.value.deleteConfirmEntries shouldBe listOf(entry)
    }

    @Test
    fun `a delete for entries that are no longer all selected is dropped`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id))

        vm.onActionClick(HistoryActionBarItem.Delete(listOf(entry, entry2)))

        vm.overlayState.value.deleteConfirmEntries shouldBe emptyList()
    }

    @Test
    fun `a free user shares from the detail sheet`() {
        coEvery { historyRepo.getAttemptedPaths(entry.id) } returns attempted
        val vm = createVM(TestEntitlement.gate(pro = false))

        vm.showEntryDetails(entry)
        vm.shareEntry(entry)

        vm.overlayState.value.proPromptOpen shouldBe false
        startedChooser()!!.action shouldBe Intent.ACTION_CHOOSER
    }

    @Test
    fun `a pro user shares the selection`() {
        val vm = createVM(TestEntitlement.gate(pro = true))
        vm.setSelection(setOf(entry.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry)))

        vm.overlayState.value.proPromptOpen shouldBe false
        startedChooser()!!.action shouldBe Intent.ACTION_CHOOSER
    }

    @Test
    fun `dismissing the prompt closes it`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id, entry2.id))
        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))
        vm.overlayState.value.proPromptOpen shouldBe true

        vm.dismissProPrompt()

        vm.overlayState.value.proPromptOpen shouldBe false
    }

    @Test
    fun `upgrading from the prompt closes it and navigates to the upgrade screen`() {
        val vm = createVM(TestEntitlement.gate(pro = false))
        vm.setSelection(setOf(entry.id, entry2.id))
        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))

        vm.onProPromptUpgrade()

        vm.overlayState.value.proPromptOpen shouldBe false

        val events = mutableListOf<NavEvent>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch { vm.navEvents.toList(events) }
        try {
            events shouldBe listOf(NavEvent.GoTo(DestinationUpgrade))
        } finally {
            collector.cancel()
        }
    }

    /**
     * A broken billing lookup reaches the gate as a Denied decision over an unavailable entitlement.
     * Grace for an install with Pro history is the entitlement's call (it decides Granted); a
     * decision that grants nothing is denied.
     */
    @Test
    fun `a settled decision after a failed lookup still denies`() {
        val failedLookup = TestEntitlement.freeView().copy(entitlement = Entitlement.Free(FreeBasis.Unavailable))
        val vm = createVM(TestEntitlement.gate(ProDecision.Denied(failedLookup)))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))

        vm.overlayState.value.proPromptOpen shouldBe true
        startedChooser() shouldBe null
    }

    @Test
    fun `an unresolved decision denies too`() {
        val vm = createVM(TestEntitlement.gate(TestEntitlement.unresolved()))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))

        vm.overlayState.value.proPromptOpen shouldBe true
        startedChooser() shouldBe null
    }

    @Test
    fun `a selection cleared while the share gate waits drops the share`() = runTest {
        val proGate = PendingProGate()
        val vm = createVM(proGate, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))
        runCurrent()

        vm.clearSelection()
        proGate.settle(pro = true)
        advanceUntilIdle()

        startedChooser() shouldBe null
        vm.overlayState.value.proPromptOpen shouldBe false
    }

    @Test
    fun `deselecting one of two entries while the share gate waits drops the share`() = runTest {
        val proGate = PendingProGate()
        val vm = createVM(proGate, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))
        // Billing has not answered, so the gate is parked while the action bar stays live.
        runCurrent()

        vm.toggleSelection(entry2.id)
        proGate.settle(pro = true)
        advanceUntilIdle()

        startedChooser() shouldBe null
    }

    /**
     * The gate parks with [entry] and [entry2] captured; adding [entry3] to the selection while it
     * waits means the user is now looking at three selected rows, so the captured action is stale
     * and must not fire.
     */
    @Test
    fun `an entry added to the selection while the share gate waits drops the share`() = runTest {
        val proGate = PendingProGate()
        val vm = createVM(proGate, TestDispatcherProvider(StandardTestDispatcher(testScheduler)))
        vm.setSelection(setOf(entry.id, entry2.id))

        vm.onActionClick(HistoryActionBarItem.Share(listOf(entry, entry2)))
        // Billing has not answered, so the gate is parked while the action bar stays live.
        runCurrent()

        vm.toggleSelection(entry3.id)
        proGate.settle(pro = true)
        advanceUntilIdle()

        startedChooser() shouldBe null
    }
}
