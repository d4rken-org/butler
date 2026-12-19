package eu.darken.butler.workspace.ui.workspaces

import android.app.Activity
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.butler.common.WebpageTool
import eu.darken.butler.common.compose.tour.GuidedTourController
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.bugreport.BugReportRepo
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.error.ErrorIncident
import eu.darken.butler.common.error.ErrorIncidentStore
import eu.darken.butler.common.error.ErrorReportPackager
import eu.darken.butler.common.error.ErrorReportTool
import eu.darken.butler.common.flow.SingleEventFlow
import eu.darken.butler.common.flow.combine
import eu.darken.butler.common.navigation.Nav
import eu.darken.butler.common.navigation.upgrade
import eu.darken.butler.common.review.ReviewTool
import eu.darken.butler.common.ui.ViewModel4
import eu.darken.butler.main.core.motd.MotdRepo
import eu.darken.butler.main.core.motd.MotdState
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.upgrade.hasProAccess
import eu.darken.butler.workspace.contracts.bugreport.BugReportArguments
import eu.darken.butler.workspace.contracts.explorer.ExplorerArguments
import eu.darken.butler.workspace.contracts.viewer.ViewerArguments
import eu.darken.butler.common.ca.CaString
import eu.darken.butler.workspace.core.OpenInNewTabsUseCase
import eu.darken.butler.workspace.core.PendingWorkspaceConfirmation
import eu.darken.butler.workspace.core.RenderedWorkspaceStacks
import eu.darken.butler.workspace.core.Workspace
import eu.darken.butler.workspace.core.label
import eu.darken.butler.workspace.core.WorkspaceStackChain
import eu.darken.butler.workspace.core.WorkspaceStacks
import eu.darken.butler.workspace.ui.WorkspacePageHostEntry
import eu.darken.butler.workspace.ui.template.WorkspaceTemplate
import eu.darken.butler.workspace.ui.template.availableTemplates
import eu.darken.butler.workspace.ui.template.newTabTemplate
import eu.darken.butler.workspace.ui.template.newTabTypeName
import eu.darken.butler.workspace.core.WorkspaceAction
import eu.darken.butler.workspace.core.WorkspaceEvent
import eu.darken.butler.workspace.core.WorkspaceRemote
import eu.darken.butler.workspace.core.WorkspaceRepo
import eu.darken.butler.workspace.core.WorkspaceSettings
import eu.darken.butler.workspace.core.undo.ClosedWorkspaceStash
import eu.darken.butler.workspace.core.layout.RailButtonPlacement
import eu.darken.butler.workspace.core.layout.WorkspacePanelMode
import eu.darken.butler.workspace.core.session.SessionRestorationException
import eu.darken.butler.workspace.ui.WorkspacePageManager
import eu.darken.butler.workspace.ui.WorkspaceVisibilityTracker
import eu.darken.butler.workspace.ui.dialogs.ManagerDialog
import eu.darken.butler.workspace.ui.dialogs.ManagerDialogAction
import eu.darken.butler.workspace.ui.feedback.BannerState
import eu.darken.butler.workspace.ui.floatingbar.WorkspaceBarCollapseStates
import eu.darken.butler.workspace.ui.scroll.WorkspaceScrollPositions
import eu.darken.butler.workspace.ui.session.WorkspaceSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.uuid.Uuid


@HiltViewModel
class WorkspacesViewModel @Inject constructor(
    dispatchers: DispatcherProvider,
    upgradeRepo: UpgradeRepo,
    private val workspaceRepo: WorkspaceRepo,
    private val workspaceSettings: WorkspaceSettings,
    private val savedStateHandle: SavedStateHandle,
    val workspacePageManager: WorkspacePageManager,
    private val sessionManager: WorkspaceSessionManager,
    private val motdRepo: MotdRepo,
    private val webpageTool: WebpageTool,
    private val errorReportTool: ErrorReportTool,
    private val errorReportPackager: ErrorReportPackager,
    private val errorIncidentStore: ErrorIncidentStore,
    private val bugReportRepo: BugReportRepo,
    private val openInNewTabsUseCase: OpenInNewTabsUseCase,
    private val reviewTool: ReviewTool,
    private val guidedTourController: GuidedTourController,
    private val closedStash: ClosedWorkspaceStash,
    private val workspaceTemplates: Set<@JvmSuppressWildcards WorkspaceTemplate>,
    val pageHosts: Map<Workspace.Type, @JvmSuppressWildcards WorkspacePageHostEntry>,
    val scrollPositions: WorkspaceScrollPositions,
    val barCollapseStates: WorkspaceBarCollapseStates,
    val pagerVisibility: WorkspaceVisibilityTracker,
) : ViewModel4(dispatchers, logTag("Workspace", "Screen", "VM")) {

    private val hiddenMotdIds = MutableStateFlow<Set<Uuid>>(emptySet())

    private val _bannerStates = MutableStateFlow<Map<Workspace.Id, BannerState>>(emptyMap())
    val bannerStates = _bannerStates.asStateFlow()

    /** The undo bar, offered only once the close it belongs to is complete and safe to take back. */
    val closedFeedback = closedStash.feedback

    private val _showClearSessionConfirmation = MutableStateFlow(false)
    val showClearSessionConfirmation = _showClearSessionConfirmation.asStateFlow()

    // Unified dialog registry - single source of truth
    private val _managerDialogs = MutableStateFlow<List<ManagerDialog>>(emptyList())
    val managerDialogs: StateFlow<List<ManagerDialog>> = _managerDialogs

    val shareIntentEvent = SingleEventFlow<Intent>()

    private val _pendingErrorShare = MutableStateFlow<PendingErrorShare?>(null)

    /** A frozen incident waiting for the user to consent to sharing it. */
    val pendingErrorShare: StateFlow<PendingErrorShare?> = _pendingErrorShare

    data class PendingErrorShare(
        val incident: ErrorIncident,
        val summary: String?,
    )

    init {
        sessionManager.state
            .onEach { restorationState ->
                log(tag, INFO) { "Restoration state updated: $restorationState" }
                if (restorationState is WorkspaceSessionManager.State.Error) {
                    // Frozen here and captured by the callback rather than read back when the user
                    // taps Share: a dialog raised for an older failure must not share a newer one.
                    val incident = errorIncidentStore.remember(
                        error = restorationState.exception,
                        context = mapOf("session.phase" to restorationState.toString()),
                    )
                    val exception = SessionRestorationException(
                        cause = restorationState.exception,
                        onRequestClearSession = { _showClearSessionConfirmation.value = true },
                        onRequestShareError = { shareSessionError(incident) },
                    )
                    errorEvents.emitBlocking(exception)
                }
            }
            .launchInViewModel()

        // Store and restore WorkspacePageManager from saved state
        workspacePageManager.initializeFromSavedState(savedStateHandle)
        workspacePageManager.state
            .onEach { state -> savedStateHandle["workspaceUIState"] = state }
            .launchInViewModel()
        // After session restore, so ids it has yet to register keep their access times.
        sessionManager.state
            .filter { it != WorkspaceSessionManager.State.Restoring }
            .take(1)
            .onEach {
                val liveIds = workspaceRepo.peekInfos().map { info -> info.id }.toSet()
                workspacePageManager.retainAccessTimes(liveIds)
            }
            .launchInViewModel()

        // Observe pending confirmations and populate unified dialog registry. The layout is an input
        // because who can host a close confirmation changes with it: a pane reassignment, a modal
        // opening or the anchor closing all move the question to a different host.
        combine(
            workspaceRepo.pendingConfirmations,
            workspacePageManager.state,
            workspaceRepo.state,
        ) { confirmations, uiState, repoState ->
            log(tag) { "Pending confirmations updated: ${confirmations.size}" }
            val hosts = renderedHosts(infos = repoState.infos, uiState = uiState)
            val stacks = WorkspaceStacks(repoState.infos)

            confirmations.mapNotNull { (confirmationId, confirmation) ->
                when (val data = confirmation.data) {
                    is PendingWorkspaceConfirmation.ConfirmationData.WorkspaceLimitReached -> {
                        ManagerDialog.Global.WorkspaceLimitReached(
                            id = confirmationId,
                            currentCount = data.currentCount,
                            limit = data.limit,
                            candidates = data.candidates,
                            canRecover = data.canRecover,
                            minToClose = data.minToClose,
                        )
                    }
                    is PendingWorkspaceConfirmation.ConfirmationData.BatchWorkspaceCreation -> {
                        // Nothing to ask without a pane: the confirmation belongs to what that pane
                        // was doing, and there is no window variant of it.
                        val targetId = confirmation.sourceWorkspaceId
                            ?: uiState.focusedWorkspaceId
                            ?: run {
                                log(tag, WARN) { "No target workspace for confirmation $confirmationId" }
                                return@mapNotNull null
                            }
                        ManagerDialog.WorkspaceTargeted.BatchCreationConfirmation(
                            id = confirmationId,
                            targetWorkspaceId = targetId,
                            totalCount = data.totalCount,
                        )
                    }
                    is PendingWorkspaceConfirmation.ConfirmationData.WorkspaceCloseConfirmation -> {
                        val anchorId = confirmation.sourceWorkspaceId ?: uiState.focusedWorkspaceId
                        val anchorRendered = anchorId != null && anchorId in hosts.paneRenderedIds
                        when {
                            anchorId != null && anchorId == hosts.fullScreenModalId -> {
                                ManagerDialog.WorkspaceTargeted.CloseConfirmation(
                                    id = confirmationId,
                                    targetWorkspaceId = anchorId,
                                    closingWorkspaceId = data.workspaceId,
                                    workspaceTitle = data.workspaceTitle,
                                    hasUnsavedChanges = data.hasUnsavedChanges,
                                    unsavedCount = data.unsavedCount,
                                )
                            }
                            // A pane may only ask about a close that takes it down too. Anywhere
                            // else the pane belongs to a tab the close leaves alone, and a dialog
                            // scrimming it reads as that tab being the one about to go.
                            anchorId != null && data.hostInClosingSubtree && anchorRendered -> {
                                ManagerDialog.WorkspaceTargeted.CloseConfirmation(
                                    id = confirmationId,
                                    targetWorkspaceId = anchorId,
                                    closingWorkspaceId = data.workspaceId,
                                    workspaceTitle = data.workspaceTitle,
                                    hasUnsavedChanges = data.hasUnsavedChanges,
                                    unsavedCount = data.unsavedCount,
                                )
                            }
                            else -> ManagerDialog.Global.CloseConfirmation(
                                id = confirmationId,
                                closingWorkspaceId = data.workspaceId,
                                workspaceTitle = data.workspaceTitle,
                                hasUnsavedChanges = data.hasUnsavedChanges,
                                unsavedCount = data.unsavedCount,
                                // An anchor nothing renders protects no pane, and naming it would
                                // make the jump defend a pane that is not there.
                                selectionSourceWorkspaceId = anchorId?.takeIf { anchorRendered },
                                // Nothing can put a tab on screen whose ownership chain is broken,
                                // so a jump offered for it would cancel the close and go nowhere.
                                canGoToWorkspace = stacks.rootOf(data.workspaceId) != null,
                            )
                        }
                    }
                }
            }
        }
            .onEach { _managerDialogs.value = it }
            .launchInViewModel()

        // A tab that failed to initialize keeps showing that failure until it is closed, so the
        // incident is frozen on the transition, not when the user reaches for Share.
        workspaceRepo.state
            .map { repoState ->
                repoState.infos.mapNotNull { info ->
                    (info.lifecycleState as? Workspace.LifecycleState.Error)
                        ?.let { Triple(info.id, info.type, it.error) }
                }
            }
            .distinctUntilChanged()
            .onEach { failures ->
                failures.forEach { (workspaceId, type, error) ->
                    errorIncidentStore.remember(
                        error = error,
                        context = mapOf(
                            "workspace.id" to workspaceId.toString(),
                            "workspace.type" to type.name,
                        ),
                    )
                }
            }
            .launchInViewModel()

        // Observe workspace events for banner feedback
        workspaceRepo.events
            .onEach { event ->
                when (event) {
                    is WorkspaceEvent.BatchCreationCompleted -> {
                        log(tag, INFO) { "BatchCreationCompleted: $event" }

                        val targetWorkspaceId = event.sourceWorkspaceId
                            ?: workspacePageManager.state.value.focusedWorkspaceId

                        if (targetWorkspaceId != null) {
                            val bannerState = if (event.failureCount == 0 && event.skippedCount == 0) {
                                BannerState.Success(event.successCount)
                            } else {
                                BannerState.Partial(event.successCount, event.failureCount, event.skippedCount)
                            }

                            // Auto-dismiss is owned by the banner UI, which pauses its countdown
                            // while the workspace's content layer is covered by a modal. A timer
                            // here would expire regardless and swallow the banner unseen.
                            _bannerStates.update { states ->
                                states + (targetWorkspaceId to bannerState)
                            }
                        }
                    }
                    is WorkspaceEvent.CloseRefused -> {
                        log(tag, INFO) { "CloseRefused: $event" }

                        // The host is where the request came from, which for a close invoked in a
                        // stacked child is that child - the parent's banner would be behind it.
                        val targetWorkspaceId = event.hostId
                            ?: workspacePageManager.state.value.focusedWorkspaceId

                        if (targetWorkspaceId != null) {
                            _bannerStates.update { states ->
                                states + (targetWorkspaceId to BannerState.CloseBlocked(event.busyWorkspaceIds.size))
                            }
                        }
                    }
                    else -> {} // Ignore other events
                }
            }
            .launchInViewModel()

        // Once session restore settles (this VM only exists post-onboarding), surface a fresh crash
        // report as a focused workspace. Wait for a terminal state — restore-disabled users never
        // reach Restored, so Disabled must also qualify; Error is left to the error handler above.
        sessionManager.state
            .filter {
                it is WorkspaceSessionManager.State.Restored || it == WorkspaceSessionManager.State.Disabled
            }
            .take(1)
            .onEach { surfaceUnseenCrashReportIfAny() }
            .launchInViewModel()

        log(tag) { "WorkspacesViewModel initialization complete" }
    }

    private suspend fun surfaceUnseenCrashReportIfAny() {
        if (!bugReportRepo.hasUnseenCrashes.first()) return
        log(tag, INFO) { "Unseen crash report present — surfacing bug report workspace" }

        val targetId = when (
            val result = workspaceRepo.execute(
                WorkspaceAction.Create(
                    type = Workspace.Type.BUG_REPORT,
                    arguments = BugReportArguments.Default(),
                ),
            )
        ) {
            is WorkspaceAction.Create.Result.Success -> result.newId
            is WorkspaceAction.Create.Result.AlreadyOpen -> result.existingId
            is WorkspaceAction.Create.Result.LimitReached -> {
                log(tag, WARN) { "Bug report workspace creation unexpectedly limited" }
                null
            }
            else -> null
        } ?: return

        workspacePageManager.setLayout(mapOf(0 to targetId), focusedId = targetId)
    }

    /** What the layout currently on screen can host a workspace-targeted dialog in. */
    private class RenderedHosts(
        val fullScreenModalId: Workspace.Id?,
        val paneRenderedIds: Set<Workspace.Id>,
    )

    /**
     * Resolved from the same walk [State] renders by: a pane composes a dialog host for its assigned
     * tab and for each modal stacked on it, the full-screen modal window only for its leaf.
     */
    private fun renderedHosts(
        infos: List<Workspace.Info>,
        uiState: WorkspacePageManager.State,
    ): RenderedHosts {
        val rendered = WorkspaceStacks(infos).renderedChains(focusedId = uiState.focusedWorkspaceId)
        return RenderedHosts(
            fullScreenModalId = rendered.fullScreen?.leaf?.id,
            paneRenderedIds = uiState.visiblePaneAssignments.values
                .flatMapTo(mutableSetOf<Workspace.Id>()) { tabId ->
                    listOf(tabId) + rendered.paneLocal[tabId]?.modals.orEmpty().map { it.id }
                },
        )
    }

    private val visibleMotd = kotlinx.coroutines.flow.combine(motdRepo.motd, hiddenMotdIds) { motd, hiddenIds ->
        motd?.takeIf { it.id !in hiddenIds }
    }

    // The review tool shares its state on AppScope, so a failure there can never reach a collector
    // side handler. This one only keeps a broken review pipeline from taking the workspace state
    // (and with it the whole screen) down with it.
    private val reviewState = reviewTool.state.catch { e ->
        if (e is CancellationException) throw e
        log(tag, ERROR) { "Review state failed: ${e.asLog()}" }
        emit(ReviewTool.State())
    }

    val state = combine(
        workspaceRepo.state,
        upgradeRepo.upgradeInfo,
        workspaceSettings.swipeGesturesEnabled.flow,
        workspaceSettings.onDemandWorkspaceCreation.flow,
        workspaceSettings.paneClickToFocus.flow,
        workspaceSettings.railButtonPlacement.flow,
        workspacePageManager.state,
        visibleMotd,
        sessionManager.state,
        _managerDialogs,
        reviewState,
        guidedTourController.session,
        workspaceSettings.defaultNewTabType.flow,
        workspaceTemplates.availableTemplates(),
    ) { repoState, upgradeInfo, swipeGesturesEnabled, onDemandWorkspaceCreation, paneClickToFocus, railButtonPlacement, uiState, motd, restorationState, dialogs, review, tourSession, defaultNewTabType, templates ->
        val base = State(
            state = repoState,
            focusedWorkspace = uiState.focusedWorkspaceId,
            selectedWorkspaces = uiState.selectedWorkspaces,
            visiblePaneSelections = uiState.visiblePaneAssignments,
            isUpgraded = upgradeInfo.hasProAccess,
            swipeGesturesEnabled = swipeGesturesEnabled,
            onDemandWorkspaceCreation = swipeGesturesEnabled && onDemandWorkspaceCreation,
            paneClickToFocus = paneClickToFocus,
            railButtonPlacement = railButtonPlacement,
            motd = motd,
            currentPaneCount = uiState.currentPaneCount,
            isRestoring = restorationState == WorkspaceSessionManager.State.Restoring,
            // Display only, resolved by the helper the create path and the settings picker use, so
            // the placeholder card cannot name a type the swipe would not actually open, and names
            // it the way the picker offered it.
            newTabTypeName = templates.newTabTypeName(defaultNewTabType),
        )

        // Asking for a favor is the lowest-priority surface there is: anything that asks the user
        // for a decision, or covers the screen, has to win over it. Both modal buckets have to be
        // checked: a chain lands in exactly one of them, so either one alone would miss a case.
        // A guided tour scrims the whole screen, so the card would render dimmed and untappable
        // underneath it.
        val isQuiet = motd == null &&
            !uiState.isManagerOverlayVisible &&
            dialogs.isEmpty() &&
            base.fullScreenModalWorkspace == null &&
            base.paneLocalModalChains.isEmpty() &&
            tourSession == null

        base.copy(showReviewCard = review.shouldAskForReview && isQuiet)
    }.asStateFlow()

    /**
     * What a new tab opens as: the type the user picked, or the templates picker when they did not
     * pick one, or picked one that is currently unavailable.
     */
    private suspend fun newTabCreateRequest(): WorkspaceAction.Create {
        val stored = workspaceSettings.defaultNewTabType.value()
        val template = workspaceTemplates.availableTemplates().first().newTabTemplate(stored)
        return template?.let { WorkspaceAction.Create(it.type, it.arguments) } ?: WorkspaceAction.Create()
    }

    fun executeScreenAction(action: WorkspaceScreenAction) = launch {
        log(tag) { "executeScreenAction($action)" }

        when (action) {
            is WorkspaceScreenAction.Select -> {
                workspacePageManager.setLayout(mapOf(0 to action.id), focusedId = action.id)
            }
            is WorkspaceScreenAction.SelectMultiple -> {
                workspacePageManager.setSelectedWorkspaces(action.positions)
            }
            is WorkspaceScreenAction.Focus -> {
                workspacePageManager.setFocusedWorkspace(action.id)
            }
            is WorkspaceScreenAction.ToggleSelection -> {
                workspacePageManager.toggleWorkspaceSelection(action.id, action.position)
            }
            is WorkspaceScreenAction.UnassignPane -> {
                workspacePageManager.unassignWorkspace(action.id)
            }
            is WorkspaceScreenAction.SetPaneCount -> {
                log(tag) { "Setting pane count to ${action.count}" }
                workspacePageManager.setPaneCount(action.count)
                // setPaneCount suspends through its MRU auto-fill, so once it returns the layout is
                // complete and everything it placed belongs to startup rather than to a user
                // assignment. Repeat calls are ignored, only the first one arms the session manager.
                sessionManager.onInitialPaneLayoutApplied()
            }
            is WorkspaceScreenAction.Rename -> {
                log(tag, INFO) { "Renaming workspace ${action.id} to ${action.customTitle}" }
                workspaceRepo.execute(WorkspaceAction.Rename(action.id, action.customTitle))
            }
            is WorkspaceScreenAction.ResumeWorkspace -> {
                log(tag, INFO) { "Resuming paused workspace ${action.id}" }
                workspaceRepo.execute(WorkspaceAction.Resume(action.id))
            }
            is WorkspaceScreenAction.CreateOnDemand -> {
                log(tag) { "Creating workspace on-demand" }
                when (val result = workspaceRepo.execute(newTabCreateRequest())) {
                    is WorkspaceAction.Create.Result.Success -> {
                        log(tag) { "On-demand workspace created: ${result.newId}, focusing it" }
                        workspacePageManager.setLayout(mapOf(0 to result.newId), focusedId = result.newId)
                    }
                    is WorkspaceAction.Create.Result.AlreadyOpen -> {
                        log(tag) { "Singleton already open, focusing existing: ${result.existingId}" }
                        workspacePageManager.setLayout(mapOf(0 to result.existingId), focusedId = result.existingId)
                    }
                    is WorkspaceAction.Create.Result.LimitReached -> {
                        log(tag, WARN) { "On-demand workspace creation blocked - limit reached" }
                    }
                    is WorkspaceAction.Create.Result.Refused -> {
                        log(tag, WARN) { "On-demand workspace creation refused - the replaced tab is busy" }
                    }
                }
            }
            is WorkspaceScreenAction.CreateForPane -> {
                log(tag) { "Creating workspace for pane ${action.paneIndex}" }
                when (val result = workspaceRepo.execute(newTabCreateRequest())) {
                    is WorkspaceAction.Create.Result.Success -> {
                        log(tag) { "Workspace created: ${result.newId}, assigning to pane ${action.paneIndex}" }
                        val selections = workspacePageManager.state.value.selectedWorkspaces +
                            (action.paneIndex to result.newId)
                        workspacePageManager.setLayout(selections, focusedId = result.newId)
                    }
                    is WorkspaceAction.Create.Result.AlreadyOpen -> {
                        log(tag) { "Singleton already open, focusing existing: ${result.existingId} in pane ${action.paneIndex}" }
                        val selections = workspacePageManager.state.value.selectedWorkspaces +
                            (action.paneIndex to result.existingId)
                        workspacePageManager.setLayout(selections, focusedId = result.existingId)
                    }
                    is WorkspaceAction.Create.Result.LimitReached -> {
                        log(tag, WARN) { "Workspace creation blocked - limit reached" }
                    }
                    is WorkspaceAction.Create.Result.Refused -> {
                        log(tag, WARN) { "Workspace creation refused - the replaced tab is busy" }
                    }
                }
            }
            is WorkspaceScreenAction.HandleDialog -> when (val dialogAction = action.action) {
                is ManagerDialogAction.Resolve -> {
                    workspaceRepo.resolveConfirmation(dialogAction.confirmationId, dialogAction.confirmed)
                }
                is ManagerDialogAction.CancelAndGoToWorkspace -> {
                    // Sequential inside one coroutine: the confirmation has to be gone before the
                    // selection puts its tab on screen, or the dialog re-renders in that pane, and
                    // the overlay only comes down once the tab it would cover is actually there.
                    workspaceRepo.resolveConfirmation(dialogAction.confirmationId, confirmed = false)
                    // The selection waits for the tab to publish its info, which never happens for
                    // one whose ownership chain is broken - and the overlay would wait with it.
                    if (workspaceRepo.peekStacks().rootOf(dialogAction.workspaceId) != null) {
                        workspacePageManager.handleWorkspaceSelection(
                            workspaceId = dialogAction.workspaceId,
                            sourceWorkspaceId = dialogAction.sourceWorkspaceId,
                        )
                    } else {
                        log(tag, WARN) { "No ownership root for ${dialogAction.workspaceId}, not selecting it" }
                    }
                    if (dialogAction.hideManagerOverlay) workspacePageManager.hideManagerOverlay()
                }
            }
            is WorkspaceScreenAction.OpenDropInPane -> {
                val item = action.payload.items.singleOrNull()
                if (item == null) {
                    log(tag, WARN) { "OpenDropInPane needs a single item, got ${action.payload.items.size}" }
                    return@launch
                }
                log(tag) { "Opening dropped ${item.path} in pane ${action.paneIndex}" }
                val request = openInNewTabsUseCase.createRequest(
                    item = item.toOpenInNewTabsItem(),
                    createExplorerArguments = { ExplorerArguments.Default(startPath = it) },
                    createViewerArguments = { ViewerArguments.Default(filePath = it) },
                )
                when (val result = workspaceRepo.execute(request)) {
                    is WorkspaceAction.Create.Result.Success -> {
                        log(tag) { "Dropped item opened as ${result.newId} in pane ${action.paneIndex}" }
                        workspacePageManager.setLayout(
                            paneAssignmentAfterDrop(
                                current = workspacePageManager.state.value.selectedWorkspaces,
                                paneIndex = action.paneIndex,
                                workspaceId = result.newId,
                            ),
                            focusedId = result.newId,
                        )
                    }
                    is WorkspaceAction.Create.Result.AlreadyOpen -> {
                        log(tag) { "Dropped item already open as ${result.existingId}, moving it to the pane" }
                        workspacePageManager.setLayout(
                            paneAssignmentAfterDrop(
                                current = workspacePageManager.state.value.selectedWorkspaces,
                                paneIndex = action.paneIndex,
                                workspaceId = result.existingId,
                            ),
                            focusedId = result.existingId,
                        )
                    }
                    is WorkspaceAction.Create.Result.LimitReached -> {
                        log(tag, WARN) { "Workspace creation blocked - limit reached" }
                    }
                    is WorkspaceAction.Create.Result.Refused -> {
                        log(tag, WARN) { "Workspace creation refused - the replaced tab is busy" }
                    }
                }
            }
        }
    }

    fun hideMotd(id: Uuid) = launch {
        log(tag) { "hideMotd($id)" }
        hiddenMotdIds.update { it + id }
    }

    fun dismissMotd(id: Uuid) = launch {
        log(tag) { "dismissMotd($id)" }
        motdRepo.dismiss(id)
    }

    fun openMotdLink(url: String) = launch {
        log(tag) { "openMotdLink($url)" }
        webpageTool.open(url)
    }

    fun reviewNow(activity: Activity) = launch {
        log(tag) { "reviewNow($activity)" }
        reviewTool.reviewNow(activity)
    }

    fun reviewDismiss() = launch {
        log(tag) { "reviewDismiss()" }
        reviewTool.dismiss()
    }

    fun undoClose() = launch {
        log(tag, INFO) { "undoClose()" }
        // The restore runs on the repo's app scope, so this screen going away cannot abort it
        // half-way; awaiting it here only decides what we still have to place ourselves.
        when (val result = workspaceRepo.undoLastClose().await()) {
            is WorkspaceAction.UndoClose.Result.Success -> {
                // Backstop for the ticket the restore's own event usually applies. Whoever gets
                // there first wins, the other finds nothing to do.
                workspacePageManager.awaitAndApplyRestore(result.rootId, result.restoreToken)
            }
            is WorkspaceAction.UndoClose.Result.Failed -> {
                log(tag, ERROR) { "Undo failed: ${result.error.asLog()}" }
                errorEvents.emit(result.error)
            }
            else -> log(tag, WARN) { "Undo did not restore anything: $result" }
        }
    }

    // Not launched: dismiss is a plain synchronized call, and dispatching it asynchronously would
    // let a superseding entry land between the swipe settling and the coroutine running.
    fun dismissClosedFeedback(closeToken: Long) {
        log(tag) { "dismissClosedFeedback($closeToken)" }
        closedStash.dismiss(closeToken)
    }

    fun dismissBanner(workspaceId: Workspace.Id) = launch {
        log(tag) { "dismissBanner($workspaceId)" }
        _bannerStates.update { it - workspaceId }
    }

    fun dismissWorkspaceLimitDialog() {
        log(tag) { "dismissWorkspaceLimitDialog()" }
        val dialogState = _managerDialogs.value
            .filterIsInstance<ManagerDialog.Global.WorkspaceLimitReached>()
            .firstOrNull() ?: return
        workspaceRepo.resolveConfirmation(dialogState.id, confirmed = false)
    }

    fun onCloseSelectedFromLimitDialog(victims: Set<Workspace.Id>) = launch {
        log(tag) { "onCloseSelectedFromLimitDialog($victims)" }
        val dialogState = _managerDialogs.value
            .filterIsInstance<ManagerDialog.Global.WorkspaceLimitReached>()
            .firstOrNull() ?: return@launch
        // The recovery runs on the repo's app scope, so awaiting it here can be cancelled without
        // aborting it half-way; only the reporting is tied to this screen.
        val error = workspaceRepo.resolveLimitByClosing(dialogState.id, victims).await()
        if (error != null) {
            log(tag, ERROR) { "Limit recovery failed: ${error.asLog()}" }
            errorEvents.emit(error)
        }
    }

    fun onUpgradeFromLimitDialog() {
        log(tag) { "onUpgradeFromLimitDialog()" }
        val dialogState = _managerDialogs.value
            .filterIsInstance<ManagerDialog.Global.WorkspaceLimitReached>()
            .firstOrNull() ?: return
        workspaceRepo.resolveConfirmation(dialogState.id, confirmed = false)
        navTo(Nav.Main.upgrade())
    }

    fun dismissClearSessionConfirmation() {
        log(tag) { "dismissClearSessionConfirmation()" }
        _showClearSessionConfirmation.value = false
    }

    fun confirmClearSession() = launch {
        log(tag) { "confirmClearSession()" }
        _showClearSessionConfirmation.value = false
        sessionManager.clearSession()
    }

    private fun shareSessionError(incident: ErrorIncident) {
        log(tag) { "shareSessionError(${incident.incidentId})" }
        requestErrorShare(incident, "Session restoration failed")
    }

    fun shareWorkspaceError(workspaceId: Workspace.Id, error: Throwable) = launch {
        log(tag) { "shareWorkspaceError($workspaceId, $error)" }
        val incident = errorIncidentStore.getOrFreeze(
            error = error,
            context = mapOf("workspace.id" to workspaceId.toString()),
        )
        requestErrorShare(incident, "Workspace initialization failed")
    }

    private fun requestErrorShare(incident: ErrorIncident, summary: String) {
        // Pinned for as long as the consent holds it: the store evicts at 32 entries and takes the
        // evicted incident's log trail with it, which the packager still has to read.
        errorIncidentStore.pin(incident)
        val replaced = _pendingErrorShare.getAndUpdate { PendingErrorShare(incident, summary) }
        // Released even when it names the same incident: replacing a consent hands over one hold,
        // while a confirmed share still packaging that incident keeps its own.
        replaced?.let { errorIncidentStore.unpin(it.incident) }
    }

    /**
     * Takes the pending share and clears it in one step, so a double tap on the consent packages
     * once instead of twice.
     */
    fun confirmErrorShare() {
        val pending = _pendingErrorShare.getAndUpdate { null } ?: return
        log(tag, INFO) { "confirmErrorShare(${pending.incident.incidentId})" }
        val packaging = vmScope.launch {
            val packaged = errorReportPackager.packageReport(pending.incident, pending.summary)
            shareIntentEvent.tryEmit(errorReportTool.createShareChooserIntent(packaged))
        }
        // On the job, not in a finally: the take above puts this hold out of reach of onCleared,
        // and a coroutine cancelled before it starts never runs its own body.
        packaging.invokeOnCompletion { errorIncidentStore.unpin(pending.incident) }
    }

    fun dismissErrorShare() {
        log(tag) { "dismissErrorShare()" }
        _pendingErrorShare.getAndUpdate { null }?.let { errorIncidentStore.unpin(it.incident) }
    }

    override fun onCleared() {
        // The consent can die with the activity, so neither confirm nor dismiss runs and the hold
        // would outlive the process' need for it.
        _pendingErrorShare.getAndUpdate { null }?.let { errorIncidentStore.unpin(it.incident) }
        super.onCleared()
    }

    data class State(
        private val state: WorkspaceRemote.State,
        val focusedWorkspace: Workspace.Id?,
        val selectedWorkspaces: Map<Int, Workspace.Id>,
        val visiblePaneSelections: Map<Int, Workspace.Id> = emptyMap(),
        val isUpgraded: Boolean,
        val swipeGesturesEnabled: Boolean = true,
        val onDemandWorkspaceCreation: Boolean = true,
        val paneClickToFocus: Boolean = true,
        val railButtonPlacement: RailButtonPlacement = RailButtonPlacement.LEADING,
        val motd: MotdState? = null,
        val currentPaneCount: Int = 1,
        val isRestoring: Boolean = false,
        val showReviewCard: Boolean = false,
        val newTabTypeName: CaString = Workspace.Type.TEMPLATES.label,
    ) {
        val portraitPanelMode: WorkspacePanelMode
            get() = state.portraitPanelMode

        val landscapePanelMode: WorkspacePanelMode
            get() = state.landscapePanelMode

        val focused: Workspace.Id?
            get() = focusedWorkspace

        /**
         * Every pane assignment, including indices this layout does not render. Pane assignment
         * reads this so moving a workspace between panes does not silently drop the arrangement a
         * wider layout left behind. Use [visibleSelected] for anything the user sees.
         */
        val selected: Map<Int, WorkspacePaneInfo>
            get() = selectedWorkspaces.toPaneInfos()

        /** The assignments this layout actually shows - what pane numbers may be derived from. */
        val visibleSelected: Map<Int, WorkspacePaneInfo>
            get() = visiblePaneSelections.toPaneInfos()

        private fun Map<Int, Workspace.Id>.toPaneInfos(): Map<Int, WorkspacePaneInfo> = this
            .mapNotNull { (position, id) ->
                tabWorkspaces.find { it.id == id }?.let { position to it.asPaneInfo() }
            }
            .toMap()

        val all: List<Workspace.Info>
            get() = state.infos

        /**
         * Workspaces that should render in panes/tabs.
         * Only includes normal workspaces (not sub-workspaces).
         * Sub-workspaces render as overlays (either Dialog or Box within parent pane).
         */
        val tabWorkspaces: List<Workspace.Info>
            get() = state.infos.filter { !it.isSubWorkspace }

        /**
         * What this layout puts on screen, resolved by the shared ownership walk. Shared on purpose:
         * auto-pause decides what is idle from the same resolution, and the two disagreeing is what
         * let a rendered modal be treated as unseen.
         */
        private val renderedStacks: RenderedWorkspaceStacks by lazy {
            WorkspaceStacks(state.infos).renderedChains(focusedId = focusedWorkspace)
        }

        /**
         * Deepest modal of the chain that should render as a full-screen Dialog covering all panes,
         * or null when no chain qualifies. See [WorkspaceStackChain.isFullScreen].
         *
         * Mutually exclusive with [paneLocalModalChains]: every resolved chain lands in exactly one
         * of the two, so a chain is never rendered twice.
         */
        val fullScreenModalWorkspace: Workspace.Info?
            get() = renderedStacks.fullScreen?.leaf

        /**
         * Modal chains that render inside their owning tab's pane, keyed by that tab.
         *
         * Each value is nearest-tab-first, so a pane can stack it directly: index 0 sits on the
         * tab's own workspace, index 1 on that, and so on. Independent of the pane count - on a
         * single-pane layout the owning tab is the pager page the chain stacks inside.
         */
        val paneLocalModalChains: Map<Workspace.Id, List<Workspace.Info>>
            get() = renderedStacks.paneLocal.mapValues { (_, chain) -> chain.modals }

        /**
         * Operation counts per tab, aggregated over the tab's whole ownership unit - the same walk
         * the manager's cards use, so a modal's running save marks the tab it is stacked on.
         *
         * Keyed by tab id, and only tabs: a stacked child is counted into its owner's entry rather
         * than getting one of its own, because the rail lists no entry for it.
         */
        val unitOps: Map<Workspace.Id, UnitOps> by lazy {
            val stacks = WorkspaceStacks(state.infos)
            tabWorkspaces.associate { tab ->
                val members = stacks.unitOf(tab.id) ?: listOf(tab)
                tab.id to UnitOps(
                    operations = members.sumOf { it.operationCount },
                    active = members.sumOf { it.activeCount },
                )
            }
        }

        /**
         * The tab that owns [focused], i.e. the pager page / pane the user is working in. Null when
         * nothing is focused or the focused id's caller chain is dangling or cyclic.
         *
         * The raw [focused] id is not usable for anything keyed on tabs: a stacked child never
         * appears in [tabWorkspaces], so looking it up there yields nothing.
         */
        val focusedRootId: Workspace.Id?
            get() = focusedWorkspace?.let { WorkspaceStacks(state.infos).rootOf(it)?.id }
    }

    /** What one tab's ownership unit is working on, as the rail marks it. */
    data class UnitOps(
        val operations: Int = 0,
        val active: Int = 0,
    )
}
