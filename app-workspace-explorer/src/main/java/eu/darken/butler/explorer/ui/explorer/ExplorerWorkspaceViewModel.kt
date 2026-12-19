package eu.darken.butler.explorer.ui.explorer

import android.content.Context
import android.net.Uri
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.ca.CaString
import eu.darken.butler.common.ca.toCaString
import eu.darken.butler.common.coroutine.DispatcherProvider
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.datastore.valueBlocking
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.error.ErrorIncidentStore
import eu.darken.butler.common.error.causeChain
import eu.darken.butler.common.files.APath
import eu.darken.butler.common.files.ArchivePath
import eu.darken.butler.common.files.LookupOptions
import eu.darken.butler.common.storage.StorageEnvironment
import eu.darken.butler.common.storage.saf.SAFPickerIntentBuilder
import eu.darken.butler.common.storage.saf.StorageProviderSuggester
import eu.darken.butler.common.storage.saf.StorageProviderSuggestion
import eu.darken.butler.common.files.GatewaySwitch
import eu.darken.butler.common.files.archive.ArchiveFormat
import eu.darken.butler.common.files.archive.ArchivePasswordRequiredException
import eu.darken.butler.common.files.archive.ArchivePasswordStore
import eu.darken.butler.common.files.archive.CompressionPreset
import eu.darken.butler.common.files.TextFileDetector
import eu.darken.butler.common.files.actions.PathActionIssue
import eu.darken.butler.common.files.errors.WriteException
import eu.darken.butler.common.files.extensions.isDirectory
import eu.darken.butler.common.files.extensions.matches
import eu.darken.butler.common.files.saf.location.SAFLocationManager
import eu.darken.butler.common.files.network.NetworkCredentialAvailability
import eu.darken.butler.common.files.network.NetworkEndpointState
import eu.darken.butler.common.files.network.NetworkLocation
import eu.darken.butler.common.files.network.NetworkLocationRepo
import eu.darken.butler.common.files.sftp.SftpConnectionTester
import eu.darken.butler.common.files.sftp.SftpHostKeyChangedException
import eu.darken.butler.common.files.sftp.credentials.SftpCredentialStore
import eu.darken.butler.common.files.sftp.location.SftpLocationManager
import eu.darken.butler.common.files.smb.SmbConnectionTester
import eu.darken.butler.common.files.smb.credentials.SmbCredentialStore
import eu.darken.butler.common.files.smb.credentials.SmbCredentialUnavailableException
import eu.darken.butler.common.files.smb.location.SmbLocationManager
import eu.darken.butler.common.files.validation.FilenameValidator
import eu.darken.butler.common.files.webdav.WebDavCertificateException
import eu.darken.butler.common.files.webdav.WebDavConnectionTester
import eu.darken.butler.common.files.webdav.credentials.WebDavCredentialStore
import eu.darken.butler.common.files.webdav.location.WebDavLocationManager
import eu.darken.butler.common.flow.SingleEventFlow
import eu.darken.butler.common.flow.combine as combineMany
import eu.darken.butler.common.issue.Issue
import eu.darken.butler.common.navigation.Nav
import eu.darken.butler.common.navigation.destSetup
import eu.darken.butler.common.navigation.upgrade
import eu.darken.butler.common.trash.TrashManager
import eu.darken.butler.common.trash.TrashRepo
import eu.darken.butler.common.trash.TrashSettings
import eu.darken.butler.common.ui.ViewModel4
import eu.darken.butler.explorer.R
import eu.darken.butler.explorer.core.DefaultStartLocation
import eu.darken.butler.explorer.core.ExplorerBreadcrumb
import eu.darken.butler.explorer.core.ExplorerNavigation
import eu.darken.butler.explorer.core.ExplorerSettings
import eu.darken.butler.explorer.core.ExplorerTabViewStore
import eu.darken.butler.explorer.core.ExplorerViewStyle
import eu.darken.butler.explorer.core.ExplorerWorkspace
import eu.darken.butler.explorer.core.FileIntentHelper
import eu.darken.butler.explorer.core.FileTypeFilter
import eu.darken.butler.workspace.core.appattribution.AppAttribution
import eu.darken.butler.workspace.core.appattribution.AppAttributor
import eu.darken.butler.workspace.core.preview.FolderPreviewObserver
import eu.darken.butler.workspace.core.preview.FolderPreviewResolver
import eu.darken.butler.explorer.core.FilterState
import eu.darken.butler.explorer.core.SortSettings
import eu.darken.butler.explorer.core.NetworkSignInRequest
import eu.darken.butler.explorer.core.SftpPrivateKeyReader
import eu.darken.butler.explorer.core.networkSignInRequest
import eu.darken.butler.explorer.core.engine.ExplorerItem
import eu.darken.butler.explorer.core.engine.ExplorerLocation
import eu.darken.butler.explorer.core.engine.toFileListing
import eu.darken.butler.explorer.core.favorites.ExplorerFavoritesRepo
import eu.darken.butler.explorer.core.favorites.FavoriteItem
import eu.darken.butler.explorer.core.favorites.FavoriteFeedback
import eu.darken.butler.explorer.core.favorites.applyFavoritePriority
import eu.darken.butler.explorer.core.hidden.ExplorerHiddenPathsRepo
import eu.darken.butler.explorer.core.hidden.HiddenMembership
import eu.darken.butler.explorer.core.hidden.HiddenPaths
import eu.darken.butler.explorer.core.hidden.HideFeedback
import eu.darken.butler.explorer.core.ArchiveCompressionDefaults
import eu.darken.butler.explorer.core.operations.ExplorerCommand
import eu.darken.butler.explorer.core.sizes.DirectorySizeStore
import eu.darken.butler.explorer.core.sorting.ExplorerItemSorter
import eu.darken.butler.explorer.core.sorting.rules.ExplorerTabSortStore
import eu.darken.butler.explorer.core.sorting.rules.FolderSortRulesRepo
import eu.darken.butler.explorer.core.sorting.rules.SortRuleLayer
import eu.darken.butler.explorer.core.sorting.rules.TabSortRule
import eu.darken.butler.explorer.core.sorting.rules.sortPathKey
import eu.darken.butler.explorer.ui.explorer.actions.DefaultActionProvider
import eu.darken.butler.explorer.ui.explorer.actions.ExplorerActionBarItem
import eu.darken.butler.explorer.ui.explorer.dialogs.CreateItemResult
import eu.darken.butler.explorer.ui.explorer.dialogs.CreateItemType
import eu.darken.butler.explorer.ui.explorer.dialogs.ExplorerDialogEvent
import eu.darken.butler.explorer.ui.explorer.dialogs.ExplorerDialogState
import eu.darken.butler.explorer.ui.explorer.dialogs.NetworkProtocol
import eu.darken.butler.explorer.ui.explorer.dialogs.SftpLocationFormInput
import eu.darken.butler.explorer.ui.explorer.dialogs.WebDavLocationFormInput
import eu.darken.butler.explorer.ui.explorer.dialogs.SmbLocationFormInput
import eu.darken.butler.explorer.ui.explorer.dialogs.ExplorerDialogState.*
import eu.darken.butler.explorer.ui.explorer.dialogs.ExplorerDialogState.ItemInfo.InfoContext.SingleNetwork.Capacity as SingleNetworkCapacity
import eu.darken.butler.explorer.ui.explorer.dialogs.FilterOptionsResult
import eu.darken.butler.explorer.ui.explorer.dialogs.RenameResult
import eu.darken.butler.explorer.ui.explorer.dialogs.RevealedPassword
import eu.darken.butler.explorer.ui.explorer.dialogs.SortOptionsResult
import eu.darken.butler.explorer.ui.explorer.dialogs.SortScope
import eu.darken.butler.explorer.ui.explorer.dnd.validateDropDestination
import eu.darken.butler.explorer.ui.explorer.dnd.validateFolderDrop
import eu.darken.butler.explorer.ui.explorer.dnd.validateTrashDrop
import eu.darken.butler.explorer.ui.explorer.util.ExplorerSelectionState
import eu.darken.butler.explorer.ui.explorer.util.ItemInfoCalculator
import eu.darken.butler.explorer.ui.picker.ExplorerPickerHelper
import eu.darken.butler.permissions.core.PathRequirements
import eu.darken.butler.permissions.core.SAFPickerGrant
import eu.darken.butler.upgrade.UpgradeRepo
import eu.darken.butler.workspace.contracts.dnd.WorkspaceDragPayload
import eu.darken.butler.workspace.contracts.editor.EditorArguments
import eu.darken.butler.workspace.contracts.explorer.ExplorerArguments
import eu.darken.butler.workspace.contracts.explorer.PickerConfig
import eu.darken.butler.workspace.contracts.viewer.ViewerArguments
import eu.darken.butler.workspace.core.NoAppForFileException
import eu.darken.butler.workspace.core.OpenInNewTabsUseCase
import eu.darken.butler.workspace.core.OpenSelectionMode
import eu.darken.butler.workspace.core.ShareIntentUseCase
import eu.darken.butler.workspace.core.Workspace
import eu.darken.butler.workspace.core.WorkspaceAction
import eu.darken.butler.workspace.core.WorkspaceEvent
import eu.darken.butler.workspace.core.WorkspaceProvider
import eu.darken.butler.workspace.core.WorkspaceRemote
import eu.darken.butler.workspace.core.cancelResult
import eu.darken.butler.workspace.core.createAndFocus
import eu.darken.butler.workspace.core.handleResult
import eu.darken.butler.workspace.core.launchPicker
import eu.darken.butler.workspace.core.clipboard.ClipboardClip
import eu.darken.butler.workspace.core.clipboard.ClipboardRepo
import eu.darken.butler.workspace.core.clipboard.ClipboardSettings
import eu.darken.butler.workspace.core.clipboard.effectiveRemoveOnPaste
import eu.darken.butler.workspace.core.operations.AppInstallLauncher
import eu.darken.butler.workspace.core.operations.Operation
import eu.darken.butler.workspace.core.operations.OperationPathPlan
import eu.darken.butler.workspace.core.operations.OperationFocusRequest
import eu.darken.butler.workspace.core.operations.skipsDeleteConfirmation
import eu.darken.butler.workspace.ui.page.WorkspacePageChrome
import eu.darken.butler.workspace.core.returnResult
import eu.darken.butler.workspace.ui.operations.OperationsDisplayState
import eu.darken.butler.workspace.ui.operations.details.OperationDialogState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.json.Json
import kotlin.time.Instant
import kotlin.uuid.Uuid
import eu.darken.butler.workspace.R as WorkspaceR

@HiltViewModel(assistedFactory = ExplorerWorkspaceViewModel.Factory::class)
class ExplorerWorkspaceViewModel @AssistedInject constructor(
    @Assisted private val id: Workspace.Id,
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
    workspaceProvider: WorkspaceProvider,
    private val workspaceRemote: WorkspaceRemote,
    private val actionProvider: DefaultActionProvider,
    private val clipboardRepo: ClipboardRepo,
    private val clipboardSettings: ClipboardSettings,
    private val openInNewTabsUseCase: OpenInNewTabsUseCase,
    private val shareIntentUseCase: ShareIntentUseCase,
    private val fileIntentHelper: FileIntentHelper,
    private val explorerSettings: ExplorerSettings,
    itemSorterFactory: ExplorerItemSorter.Factory,
    private val upgradeRepo: UpgradeRepo,
    private val filenameValidator: FilenameValidator,
    private val gatewaySwitch: GatewaySwitch,
    internal val safLocationManager: SAFLocationManager,
    private val safPickerIntentBuilder: SAFPickerIntentBuilder,
    private val storageProviderSuggester: StorageProviderSuggester,
    private val smbLocationManager: SmbLocationManager,
    private val smbCredentialStore: SmbCredentialStore,
    private val smbConnectionTester: SmbConnectionTester,
    private val sftpLocationManager: SftpLocationManager,
    private val sftpCredentialStore: SftpCredentialStore,
    private val sftpConnectionTester: SftpConnectionTester,
    private val sftpPrivateKeyReader: SftpPrivateKeyReader,
    private val webDavLocationManager: WebDavLocationManager,
    private val webDavCredentialStore: WebDavCredentialStore,
    private val webDavConnectionTester: WebDavConnectionTester,
    private val networkLocationRepo: NetworkLocationRepo,
    private val trashManager: TrashManager,
    private val trashRepo: TrashRepo,
    private val trashSettings: TrashSettings,
    private val itemInfoCalculator: ItemInfoCalculator,
    private val pickerHelper: ExplorerPickerHelper,
    private val favoritesRepo: ExplorerFavoritesRepo,
    private val hiddenPathsRepo: ExplorerHiddenPathsRepo,
    private val operationFocusRequest: OperationFocusRequest,
    private val folderPreviewResolver: FolderPreviewResolver,
    private val storageEnvironment: StorageEnvironment,
    private val folderSortRules: FolderSortRulesRepo,
    private val tabSortStore: ExplorerTabSortStore,
    private val tabViewStore: ExplorerTabViewStore,
    private val appInstallLauncher: AppInstallLauncher,
    private val json: Json,
    private val errorIncidentStore: ErrorIncidentStore,
    private val appAttributor: AppAttributor,
    private val archivePasswordStore: ArchivePasswordStore,
    chromeFactory: WorkspacePageChrome.Factory,
) : ViewModel4(dispatchers, logTag("Explorer", "Workspace", id.shortTag, "Page")) {

    private val chrome = chromeFactory.create(id, vmScope)

    val folderPreviewObserver: FolderPreviewObserver = folderPreviewResolver::observe

    private val doLaunch: (suspend CoroutineScope.() -> Unit) -> Unit = { block -> launch(block = block) }

    private val dialogs = ExplorerDialogController(
        filterState = { viewSettings.filterState.value },
        useRegexPatterns = { cachedUseRegexPatterns },
        clearSelection = ::clearSelection,
        tag = tag,
    )
    private val focus = ExplorerFocusController()
    private val favoritesController = ExplorerFavoritesController(
        favoritesRepo = favoritesRepo,
        scope = vmScope,
        doLaunch = doLaunch,
        isPickerActive = { cachedPickerConfig != null },
        revealFavorite = { path -> navigation.revealFavorite(path) },
        showRenameDialog = { path -> showFavoriteRenameDialog(path) },
        tag = tag,
    )
    private val hiddenController = ExplorerHiddenPathsController(
        hiddenPathsRepo = hiddenPathsRepo,
        upgradeRepo = upgradeRepo,
        scope = vmScope,
        doLaunch = doLaunch,
        isPickerActive = { cachedPickerConfig != null },
        isShowingHidden = { viewSettings.viewStyle.value.showHidden },
        stopShowingHidden = { viewSettings.applyToTab(viewSettings.viewStyle.value.copy(showHidden = false)) },
        navToUpgrade = ::navToUpgrade,
        tag = tag,
    )
    private val favoritesSelection = ExplorerFavoritesSelectionController(
        favoritePaths = favoritesRepo.favoritePaths,
        scope = vmScope,
        tag = tag,
    )
    private val conflicts = ExplorerOperationConflictController(
        workspaceId = id,
        pendingConflicts = chrome.pendingConflicts,
        operationFocusRequest = operationFocusRequest,
        workspace = ::getWorkspace,
        doLaunch = doLaunch,
        tag = tag,
    )
    private val safLocations = ExplorerSafLocationController(
        context = context,
        safLocationManager = safLocationManager,
        safPickerIntentBuilder = safPickerIntentBuilder,
        storageProviderSuggester = storageProviderSuggester,
        dialogs = dialogs,
        scope = vmScope,
        workspace = ::getWorkspace,
        currentLocation = { getState().currentLocation },
        clearSelection = ::clearSelection,
        onError = { errorEvents.tryEmit(it) },
        doLaunch = doLaunch,
        tag = tag,
    )
    private val smbLocations = ExplorerSmbLocationController(
        locationManager = smbLocationManager,
        credentialStore = smbCredentialStore,
        connectionTester = smbConnectionTester,
        upgradeRepo = upgradeRepo,
        navToUpgrade = ::navToUpgrade,
        dialogs = dialogs,
        workspace = ::getWorkspace,
        currentLocation = { cachedCurrentLocation },
        clearSelection = ::clearSelection,
        doLaunch = doLaunch,
        tag = tag,
        upgradeHintTimeout = { context.recommendedHintTimeout(ExplorerSmbLocationController.UPGRADE_HINT_TIMEOUT) },
    )
    private val sftpLocations = ExplorerSftpLocationController(
        locationManager = sftpLocationManager,
        credentialStore = sftpCredentialStore,
        connectionTester = sftpConnectionTester,
        keyReader = sftpPrivateKeyReader,
        upgradeRepo = upgradeRepo,
        showUpgradeHint = { smbLocations.showUpgradeHint(it) },
        dialogs = dialogs,
        launchKeyPicker = {
            val result = workspaceRemote.launchPicker(
                callerWorkspaceId = id,
                selection = PickerConfig.Selection.FileSingle,
            )
            (result as? WorkspaceAction.Create.Result.Success)?.newId
        },
        workspace = ::getWorkspace,
        currentLocation = { cachedCurrentLocation },
        clearSelection = ::clearSelection,
        doLaunch = doLaunch,
        tag = tag,
    )
    private val webDavLocations = ExplorerWebDavLocationController(
        locationManager = webDavLocationManager,
        credentialStore = webDavCredentialStore,
        connectionTester = webDavConnectionTester,
        upgradeRepo = upgradeRepo,
        showUpgradeHint = { smbLocations.showUpgradeHint(it) },
        dialogs = dialogs,
        workspace = ::getWorkspace,
        currentLocation = { cachedCurrentLocation },
        clearSelection = ::clearSelection,
        doLaunch = doLaunch,
        tag = tag,
    )
    private val networkLocations = ExplorerNetworkLocationController(
        smbLocationManager = smbLocationManager,
        sftpLocationManager = sftpLocationManager,
        webDavLocationManager = webDavLocationManager,
        locationRepo = networkLocationRepo,
        dialogs = dialogs,
        workspace = ::getWorkspace,
        currentLocation = { cachedCurrentLocation },
        clearSelection = ::clearSelection,
        onError = { errorEvents.tryEmit(it) },
        doLaunch = doLaunch,
        tag = tag,
    )
    private val trash = ExplorerTrashController(
        context = context,
        trashManager = trashManager,
        trashRepo = trashRepo,
        workspace = ::getWorkspace,
        clearSelection = ::clearSelection,
        onError = { errorEvents.tryEmit(it) },
        doLaunch = doLaunch,
        tag = tag,
    )
    private val selection: ExplorerSelectionController = ExplorerSelectionController(
        pickerConfig = { cachedPickerConfig },
        workspace = ::getWorkspace,
        selectableItems = { getState().selectionState.selectableItems },
        currentLocationId = { cachedCurrentLocation?.locationId },
        navigate = { navigate(it) },
        doLaunch = doLaunch,
        tag = tag,
    )
    private val navigation: ExplorerNavigationController = ExplorerNavigationController(
        workspaceId = id,
        workspace = ::getWorkspace,
        workspaceRemote = workspaceRemote,
        gatewaySwitch = gatewaySwitch,
        dialogs = dialogs,
        favoritesRepo = favoritesRepo,
        upgradeRepo = upgradeRepo,
        onNetworkLocked = { smbLocations.showUpgradeHint(SmbUpgradeHint.Reason.LOCKED) },
        promptSftpSignIn = { location, target -> sftpLocations.promptSignIn(location.id, target) },
        showWebDavLocationForm = { location -> webDavLocations.promptSignIn(location.id) },
        selectedItems = { selection.selectedItems.value },
        toggleSelection = { selection.toggle(it) },
        clearSelection = ::clearSelection,
        getState = ::getState,
        isOpenOnTapEnabled = { explorerSettings.openFilesOnTap.value() },
        openInViewer = ::openFileInPlace,
        openExternally = { item ->
            fileIntentHelper.openFileWithDefault(
                item = item,
                chooserTitle = context.getString(WorkspaceR.string.workspace_open_with_chooser_title),
            )
        },
        doLaunch = doLaunch,
        tag = tag,
    )
    private val openSelection = ExplorerOpenSelectionController(
        workspaceId = id,
        selectedItems = { selection.selectedItems.value },
        orderSelection = ::orderSelection,
        dialogs = dialogs,
        workspaceRemote = workspaceRemote,
        openInNewTabsUseCase = openInNewTabsUseCase,
        clearSelection = ::clearSelection,
        doLaunch = doLaunch,
        tag = tag,
    )
    @Volatile private var cachedListingState = ExplorerAwayRefreshController.ListingState.Unknown
    private val awayRefresh = ExplorerAwayRefreshController(
        listingState = { cachedListingState },
        hasSelection = { selection.selectedItems.value.isNotEmpty() },
        refresh = { navigation.retryNavigation() },
        tag = tag,
    )

    /** What the open network info sheet loads; both end when that sheet goes away. */
    @Volatile private var networkRevealJob: Job? = null
    @Volatile private var networkCapacityJob: Job? = null

    val issueState: StateFlow<Issue?> get() = conflicts.issueState
    val showIssueSheet: StateFlow<Boolean> get() = conflicts.showIssueSheet
    val showAddStorageSheet get() = safLocations.showAddStorageSheet

    val dialogEvents get() = dialogs.events

    val safPickerEvents get() = safLocations.safPickerEvents

    val shareIntentEvent = chrome.shareIntentEvent

    val pendingErrorShare = chrome.pendingErrorShare

    val toastEvents = SingleEventFlow<CaString>()

    // Reveal and highlight functionality
    data class RevealRequest(
        val path: APath<*>,
        val highlight: Boolean = true,
        val scope: Scope = Scope.Items,
        val highlightDurationMs: Long = 2000L,
        /**
         * The location this reveal was aimed at, or null for a reveal of whatever is on screen.
         * Compared against [State.listingLocationId], not [State.locationId].
         */
        val destination: String? = null,
        /**
         * Keep waiting while [destination] is the current location and still loading, instead of
         * giving up after the usual short window. Only meaningful with a [destination].
         */
        val awaitDestinationLoad: Boolean = false,
    ) {
        /** Which part of the page content holds the reveal target. */
        enum class Scope { Items, Favorites }
    }

    val revealRequests get() = navigation.revealRequests

    val pendingSAFPickerGrant: Flow<SAFPickerGrant?> get() = safLocations.pendingSAFPickerGrant

    private val workspaceSource: Flow<ExplorerWorkspace?> =
        workspaceProvider.retrieve(id).map { it as ExplorerWorkspace? }
    private val itemSorter = itemSorterFactory.create(id)
    private suspend fun getWorkspace() = workspaceSource.filterNotNull().first()
    private suspend fun getState(): State = state.filterNotNull().first()

    private val workspaceState: Flow<ExplorerWorkspace.State?> = workspaceSource.flatMapLatest { ws ->
        ws?.state ?: flowOf(null)
    }

    private val workspaceReadyState: Flow<ExplorerWorkspace.State.Ready?> = workspaceState.map {
        it as? ExplorerWorkspace.State.Ready
    }

    private val directorySizes: Flow<DirectorySizeStore.Snapshot?> = workspaceSource.flatMapLatest { ws ->
        ws?.directorySizes?.snapshot ?: flowOf(null)
    }

    // Declared here rather than beside the other controllers: it consumes workspaceReadyState, so a
    // property reference from above would read an uninitialized field.
    private val viewSettings = ExplorerViewSettingsController(
        explorerSettings = explorerSettings,
        folderSortRules = folderSortRules,
        tabSortStore = tabSortStore,
        tabViewStore = tabViewStore,
        json = json,
        workspaceId = id,
        currentLocation = workspaceReadyState.map { it?.currentLocation },
        scope = vmScope,
        doLaunch = doLaunch,
    )

    // Picker configuration (null for non-picker workspaces)
    private val pickerConfigFlow: Flow<PickerConfig?> = workspaceSource.map { it?.pickerConfig }
    @Volatile private var cachedPickerConfig: PickerConfig? = null
    @Volatile private var cachedUseRegexPatterns: Boolean = explorerSettings.useRegexPatterns.valueBlocking
    @Volatile private var cachedCurrentLocation: ExplorerLocation? = null

    /** Archives a password was submitted for whose listing has not opened since. */
    private val unlockAttempts: MutableSet<APath<*>> = ConcurrentHashMap.newKeySet()

    // SaveAs filename (only used in SaveAs picker mode)
    private val saveAsFilenameFlow: Flow<String> = workspaceSource.flatMapLatest { ws ->
        ws?.saveAsFilename ?: flowOf("")
    }

    init {
        pickerConfigFlow
            .onEach { config ->
                cachedPickerConfig = config
                // When the picker becomes active, finalize any pending favorite removal.
                // The bar is hidden in picker mode anyway; without this, returning to
                // non-picker mode within the 5s window would resurface a stale bar.
                if (config != null) {
                    favoritesController.clearFeedback()
                    hiddenController.clearFeedback()
                    favoritesSelection.clear()
                }
            }
            .launchInViewModel()

        explorerSettings.useRegexPatterns.flow
            .onEach { cachedUseRegexPatterns = it }
            .launchInViewModel()

        workspaceReadyState
            .map { it?.currentLocation }
            .onEach { location ->
                cachedCurrentLocation = location
                // Keep the selection anchored to what's actually on disk: items removed elsewhere
                // drop out of it, a metadata pass only swaps in the refreshed instances.
                selection.pruneAgainst(location)
            }
            .launchInViewModel()

        workspaceSource
            .distinctUntilChanged { old, new -> old === new }
            .onEach { awayRefresh.onWorkspace(it?.awayTracker) }
            .launchInViewModel()

        workspaceReadyState
            .onEach { ready ->
                cachedListingState = when {
                    ready == null -> ExplorerAwayRefreshController.ListingState.Unknown
                    ready.error != null -> ExplorerAwayRefreshController.ListingState.Error
                    ready.currentLocation?.isLoading != false -> ExplorerAwayRefreshController.ListingState.Loading
                    else -> ExplorerAwayRefreshController.ListingState.Settled
                }
                awayRefresh.onStateChanged()
            }
            .launchInViewModel()

        selection.selectedItems
            .onEach { awayRefresh.onStateChanged() }
            .launchInViewModel()

        // A directory that fails because the password is gone or wrong opens the sign-in form
        // instead of a dead error screen; saving it refreshes the location.
        workspaceReadyState
            .distinctUntilChangedBy { it?.error }
            .onEach { state ->
                when (val request = state?.networkSignInRequest()) {
                    is NetworkSignInRequest.Smb -> smbLocations.promptSignIn(request.locationId)
                    is NetworkSignInRequest.Sftp -> sftpLocations.promptSignIn(request.locationId)
                    is NetworkSignInRequest.WebDav -> webDavLocations.promptSignIn(request.locationId)
                    null -> Unit
                }
                val request = state?.error?.archivePasswordRequest()
                val opened = ((state?.currentLocation as? ExplorerLocation.Directory)?.path as? ArchivePath)?.container
                when {
                    // Never over another dialog; a prompt skipped that way is not queued, the error card stays.
                    request != null -> {
                        // A retry can fail more than once and only one failure carries the wrong-password
                        // flags, so a submitted attempt decides what the prompt says.
                        val attempted = request.container in unlockAttempts
                        val distinguishable = ArchiveFormat.fromFileName(request.container.name)
                            ?.capabilities
                            ?.wrongPasswordDistinguishable
                        val mayBeDamaged = request.mayBeDamaged || (attempted && distinguishable == false)
                        dialogs.showIfCurrent(
                            ExplorerDialogState.None,
                            ExplorerDialogState.ArchiveUnlock(
                                request.container,
                                request.attemptFailed || attempted,
                                mayBeDamaged,
                            ),
                        )
                    }
                    // The archive opened: a prompt raised by an earlier failure of the same retry is stale.
                    state?.error == null && opened != null && unlockAttempts.remove(opened) -> {
                        (dialogs.state.value as? ExplorerDialogState.ArchiveUnlock)
                            ?.takeIf { it.container == opened }
                            ?.let { dialogs.dismissIfCurrent(it) }
                    }
                }
            }
            .launchInViewModel()

        // A key file picked for the SFTP form lives only as long as that form.
        dialogs.state
            .onEach { sftpLocations.onDialogState(it) }
            .launchInViewModel()

        workspaceRemote.events
            .handleResult<WorkspaceEvent.PickerResult>(callerWorkspaceId = id) { sftpLocations.onKeyPickerResult(it) }
            .launchInViewModel()

        workspaceRemote.events
            .handleResult<WorkspaceEvent.ResultCancelled>(callerWorkspaceId = id) {
                sftpLocations.onKeyPickerCancelled(it)
            }
            .launchInViewModel()

        // Handle dialog events
        dialogEvents
            .onEach { event ->
                if (event is ExplorerDialogEvent.ShowDeleteConfirmation &&
                    shouldSkipDeleteConfirmation(event.items, event.initialPermanentDelete)
                ) {
                    onDeleteConfirmed(event.items, forcePermDelete = false)
                } else {
                    dialogs.handle(event)
                }
            }
            .launchInViewModel()

        // What an open network info sheet loads belongs to that sheet, so it both starts and ends
        // here: one coroutine, cancel before start, no ordering to get wrong. Keyed by sheet
        // instance because reopening the same location is a new sheet with the same locationId,
        // and a StateFlow would not report the reopen at all if it were keyed by that.
        dialogs.state
            .map { (it as? ItemInfo)?.context as? ItemInfo.InfoContext.SingleNetwork }
            .distinctUntilChangedBy { it?.sheetInstanceId }
            .onEach { sheet ->
                // Cancelling ends the delivery of a result, not the work behind it: the capacity
                // read is blocking socket I/O that only its own connect and request timeouts can
                // stop. A late result is harmless because updateSingleNetwork checks who it
                // belongs to.
                networkRevealJob?.cancel()
                networkRevealJob = null
                networkCapacityJob?.cancel()
                networkCapacityJob = null
                if (sheet == null) return@onEach
                loadNetworkCapacity(sheet, getState().currentLocation?.items)
            }
            .launchInViewModel()

        // Clear highlights when navigating to a different location
        workspaceReadyState
            .map { it?.currentLocation }
            .distinctUntilChanged { old, new -> old?.locationId == new?.locationId }
            .onEach { location ->
                navigation.clearHighlights(location?.locationId)
                // The favorites section only exists on Home, so its selection leaves with it.
                if (location !is ExplorerLocation.Home) favoritesSelection.clear()
            }
            .launchInViewModel()

        // Favorite-path changes can reorder the directory listing (favorited dirs move
        // to the top). Drop any focused-item index so focus doesn't silently land on
        // a different item after reorder. (StateFlow self-deduplicates, so no
        // distinctUntilChanged needed; drop(1) skips the initial value.)
        favoritesRepo.favoritePaths
            .drop(1)
            .onEach { focus.clear() }
            .launchInViewModel()

        // Hiding or unhiding adds or removes rows, so a kept index would land on another item.
        // The first loaded list is not a change.
        hiddenPathsRepo.state
            .filterNotNull()
            .map { it.keys }
            .distinctUntilChanged()
            .drop(1)
            .onEach { focus.clear() }
            .launchInViewModel()

        // A calculation is only worth anything once the listing ranks by it, so a finished scan
        // flips the tab to size sort - once per root, because the user is free to sort differently
        // afterwards. What the folder sorted by before is kept with the scan and put back when the
        // sizes are discarded.
        workspaceSource
            .flatMapLatest { ws -> ws?.directorySizes?.snapshot?.map { ws to it } ?: emptyFlow() }
            .onEach { (ws, sizes) ->
                sizes.scans.values
                    .filter { it.root.path !in sizes.sortSwitches }
                    .forEach { scan -> switchToSizeSort(ws, scan.root) }
            }
            .launchInViewModel()

        // A "tap to resolve" conflict notification routes here (see the controller).
        conflicts.focusRequestHandler.launchInViewModel()

        revealCreationHint()
    }

    /**
     * A tab opened to show one particular file ("Show in Explorer", "Open saved file") highlights it
     * once the tab has actually arrived at the folder it was created for.
     *
     * Waiting for the arrival is what makes the highlight stick: it is dropped on every location
     * change, and the reveal needs the listing it highlights in, so acting while the first
     * navigation or its load is still running would wipe or miss the item.
     *
     * The hint is only PEEKED at here and claimed once the items are on screen: a page torn down
     * while waiting - the tab is scrolled out of the pager, the ViewModel is recreated - would
     * otherwise carry the hint to the grave and the file would never be highlighted.
     */
    private fun revealCreationHint() = launch {
        val workspace = workspaceSource.filterNotNull().first()
        val hint = workspace.peekRevealHint() ?: return@launch
        log(tag) { "revealCreationHint(): waiting for ${hint.location.path} to reveal ${hint.path.path}" }

        awaitLoadedLocation(workspace.state, hint.location)

        if (workspace.consumeRevealHint() == null) {
            log(tag) { "revealCreationHint(): hint was already claimed elsewhere" }
            return@launch
        }
        navigation.revealItems(listOf(hint.path), highlight = true)
    }

    override fun onCleared() {
        conflicts.onCleared()
        // A pending overwrite confirmation still holds an un-submitted password; wipe it on teardown.
        (dialogs.current() as? CompressOverwriteConfirmation)?.pending?.options?.password?.fill(Char(0))
        super.onCleared()
    }

    data class State(
        internal val currentLocation: ExplorerLocation? = null,
        val locationId: String? = null,
        /**
         * The location [items] were computed for. Not the same as [locationId] whenever the engine
         * has already moved on and the processed listing has not caught up yet.
         */
        val listingLocationId: String? = null,
        val breadcrumbs: List<ExplorerBreadcrumb> = emptyList(),
        val items: List<ExplorerItem>? = null,
        val error: Throwable? = null,
        val selectionState: ExplorerSelectionState = ExplorerSelectionState(),
        val viewStyle: ExplorerViewStyle = ExplorerViewStyle.default(),
        val canGoBack: Boolean = false,
        val canGoForward: Boolean = false,
        val availableActions: List<ExplorerActionBarItem> = emptyList(),
        val dialogState: ExplorerDialogState = None,
        val setupRequirements: PathRequirements = PathRequirements(),
        val filterState: FilterState = FilterState(),
        val useRegexPatterns: Boolean = false,
        val useBackButtonForNavigation: Boolean = false,
        /** A tap opens a file, so files carry a button for their actions sheet instead. */
        val directOpenEnabled: Boolean = false,
        val pickerConfig: PickerConfig? = null,
        /**
         * The resolution that belongs to [locationId], or null while the new location's rules are
         * still being looked up. Everything sort-related is derived from this, so the UI can never
         * pair one folder with another folder's rule.
         */
        val resolvedSort: ExplorerViewSettingsController.ResolvedSort? = null,
        val sortSettings: SortSettings = SortSettings(),
        val trashEnabled: Boolean = false,
        val fileOpenActionsEnabled: Boolean = true,
        /** A picker returns a network location, it does not add or remove one. */
        val networkManagementEnabled: Boolean = true,
        val saveAsFilename: String = "",
        val disabledItems: Set<ExplorerItem> = emptySet(),
        val canConfirmSelection: Boolean = true,
        val highlightedItemIds: Set<String> = emptySet(),
        val focusedItemIndex: Int? = null,
        val unfilteredItemCount: Int = 0,
        /** Files and folders in the listing as displayed; the loader's own counts ignore filtering. */
        val visibleFileCount: Int = 0,
        val visibleDirectoryCount: Int = 0,
        val visibleTotalSize: Long? = null,
        /** Dot-named and user-hidden entries this tab is hiding here, zero while it shows them. */
        val hiddenCount: Int = 0,
        /** Ids of the user-hidden entries in [items]; empty unless the tab shows hidden entries. */
        val userHiddenIds: Set<String> = emptySet(),
        /** The folder itself has nothing in it, as opposed to nothing surviving the filtering. */
        val locationIsEmpty: Boolean = false,
        /** What recovers a listing filtering emptied; null while nothing does or it is not settled. */
        val emptyRecovery: EmptyRecovery? = null,
        val favorites: List<FavoriteItem> = emptyList(),
        val favoritePaths: List<APath<*>> = emptyList(),
        /** App badges for package-named folders, keyed by item id. */
        val appAttributions: Map<String, AppAttribution> = emptyMap(),
        /** Favorites selected in the Home section; never populated together with [selectionState]. */
        val favoriteSelection: Set<APath<*>> = emptySet(),
        val showHomeFavoritesSection: Boolean = false,
        val favoriteFeedback: FavoriteFeedback? = null,
        val hideFeedback: HideFeedback? = null,
        /**
         * A reload of the location that is already on screen - pull-to-refresh, the action bar's
         * refresh, a SAF re-grant, a trash operation. Loads for a new target are covered by the
         * skeleton rows instead and do not count, which is why this is reported by [BrowsingEngine]
         * from what triggered the load rather than derived from progress and items here: a loader
         * publishes items well before it clears its progress, so the two are not distinguishable
         * after the fact.
         */
        val isRefreshing: Boolean = false,
        /**
         * Counts refreshes. Everything from here to the UI conflates, and a refresh of unchanged
         * content can start and finish in between two of those steps - [isRefreshing] alone would
         * then never be seen as true and the refresh would produce no visible feedback at all.
         */
        val refreshId: Int = 0,
        /** When the sizes covering this folder were calculated, null while it has none. */
        val directorySizesScannedAt: Instant? = null,
        val isCalculatingSizes: Boolean = false,
        /** What the proportion bars are scaled against: the largest size in the displayed listing. */
        val largestDirectorySize: Long? = null,
    ) {
        val progress = currentLocation?.progress
        val info = currentLocation?.info

        val isFavoriteSelectionMode: Boolean get() = favoriteSelection.isNotEmpty()

        val isFilteredEmpty: Boolean
            get() = items?.isEmpty() == true && unfilteredItemCount > 0

        fun shouldShowSelection(item: ExplorerItem): Boolean {
            // Must be selectable
            if (item !in selectionState.selectableItems) return false

            // Show in multi-select picker modes (even before any items selected)
            if (pickerConfig?.selection?.isMultiSelect == true) return true

            // Show when in selection mode (normal browsing)
            return selectionState.selectedItems.isNotEmpty()
        }
    }

    /**
     * A processed listing together with the location it was computed for, and everything the chrome
     * says about it.
     *
     * The numbers travel with the rows they describe rather than being derived further downstream:
     * a combine of their own would pair one folder's rows with the previous folder's counts while a
     * navigation or a hidden-files toggle works its way through the pipeline.
     */
    internal data class ProcessedListing(
        val locationId: String,
        val items: List<ExplorerItem>,
        val visibleFileCount: Int,
        val visibleDirectoryCount: Int,
        val visibleTotalSize: Long?,
        val hiddenCount: Int,
        val userHiddenIds: Set<String>,
        val locationIsEmpty: Boolean,
        val emptyRecovery: EmptyRecovery?,
    )

    // Sorted/filtered items, shared to prevent duplicate processing
    private val processedListingFlow: Flow<ProcessedListing?> = combineMany(
        workspaceReadyState
            .map { it?.currentLocation?.items }
            .distinctUntilChanged { old, new -> old.hasSameItemsAs(new) },
        viewSettings.resolvedSort,
        viewSettings.filterState,
        explorerSettings.useRegexPatterns.flow,
        favoritesRepo.favoritePaths,
        workspaceReadyState.map { it?.currentLocation }.distinctUntilChanged { a, b -> a?.locationId == b?.locationId },
        pickerConfigFlow,
        // Only the hidden-files flag, not the whole style: mode and density are presentation-only,
        // and re-running filtering, sorting and favorite ordering for them would be wasted work on a
        // folder with thousands of entries.
        viewSettings.viewStyle.map { it.showHidden }.distinctUntilChanged(),
        hiddenPathsRepo.state,
    ) { items, resolvedSort, filterState, useRegexPatterns, favoritePaths, location, pickerConfig, showHidden, hiddenPaths ->
        // flatMapLatest does not clear this combine's last sort value, so items are only paired with
        // a resolution that was computed for the location they came from - otherwise the next
        // folder's listing would briefly render under the previous folder's sort.
        if (resolvedSort == null || location == null || resolvedSort.locationKey != location.locationId) {
            return@combineMany null
        }
        val membership = hiddenMembershipFor(hiddenPaths, location) ?: return@combineMany null
        items?.let { rawItems ->
            val processed = viewSettings.applyFilters(rawItems, filterState, useRegexPatterns, showHidden, membership)
                .let { itemSorter.sortItemsFor(location, it, resolvedSort.resolution.settings) }
                .let { applyFavoritePriority(it, location, pickerConfig, favoritePaths) }
            viewSettings.processListing(
                locationId = location.locationId,
                rawItems = rawItems,
                items = processed,
                filterState = filterState,
                useRegexPatterns = useRegexPatterns,
                showHidden = showHidden,
                membership = membership,
            )
        }
    }.shareIn(vmScope, SharingStarted.Lazily, replay = 1)

    private val processedItemsFlow: Flow<List<ExplorerItem>?> = processedListingFlow.map { it?.items }

    // Held at VM level: the state combine is rebuilt on every workspace state, and a fresh collection
    // would publish a badge-less state first.
    private val appAttributions: StateFlow<Map<String, AppAttribution>> = appAttributor.attributionsFor(
        processedItemsFlow.map { items ->
            items.orEmpty()
                .filterIsInstance<ExplorerItem.RegularDirectory>()
                .associate { it.id to it.lookup.lookedUp }
        },
    ).stateIn(vmScope, SharingStarted.Lazily, emptyMap())

    init {
        // Keep the focus controller's item count in sync so wrap-around math and
        // shrink-clamping always see the same list the page renders.
        processedItemsFlow
            .onEach { focus.updateItemCount(it?.size ?: 0) }
            .launchInViewModel()

        // Carries the location the listing was computed for, and never publishes a null: a tab being
        // paused turns this ViewModel's workspace lookup null before the collector switches off, and
        // an empty publication would reach the instance the viewer still reads its last listing from.
        workspaceSource
            .flatMapLatest { ws -> if (ws == null) emptyFlow() else processedListingFlow.filterNotNull().map { ws to it } }
            .onEach { (ws, listing) -> ws.publishFileListing(listing.locationId, listing.items.toFileListing()) }
            .launchInViewModel()
    }

    // applyFavoritePriority lives in eu.darken.butler.explorer.core.favorites for
    // independent unit-testing without VM scaffolding.

    // Optimization: Selection state only updates when items or selection changes
    private val derivedSelectionStateFlow: Flow<ExplorerSelectionState> = combine(
        processedItemsFlow,
        selection.selectedItems,
        pickerConfigFlow,
    ) { items, selectedItems, pickerConfig ->
        ExplorerSelectionState(
            selectedItems = selectedItems,
            selectableItems = items?.let { pickerHelper.filterSelectableItems(it, pickerConfig) } ?: emptySet(),
        )
    }

    val state: Flow<State?> = workspaceSource.flatMapLatest { ws ->
        if (ws == null) return@flatMapLatest emptyFlow()

        workspaceState.flatMapLatest { wsState ->
            when (wsState) {
                null,
                is ExplorerWorkspace.State.Initializing,
                is ExplorerWorkspace.State.Error -> emptyFlow()

                is ExplorerWorkspace.State.Ready -> combineMany(
                    flowOf(wsState),
                    processedListingFlow,
                    derivedSelectionStateFlow,
                    viewSettings.viewStyle,
                    dialogs.state,
                    viewSettings.resolvedSort,
                    viewSettings.filterState,
                    explorerSettings.useRegexPatterns.flow,
                    explorerSettings.useBackButtonForNavigation.flow,
                    explorerSettings.openFilesOnTap.flow,
                    pickerConfigFlow,
                    trashManager.isEnabled,
                    saveAsFilenameFlow,
                    navigation.highlightedItemIds,
                    focus.focusedIndex,
                    favoritesRepo.favorites,
                    favoritesController.feedback,
                    directorySizes,
                    favoritesSelection.selection,
                    appAttributions,
                    hiddenController.feedback,
                ) { wsStateInner, listing, selectionState, viewStyle, dialogState, resolvedSort, filterState, useRegexPatterns, useBackButtonForNavigation, openFilesOnTap, pickerConfig, recycleBinEnabled, saveAsFilename, highlightedItemIds, focusedItemIndex, favorites, favoriteFeedback, sizes, favoriteSelection, appAttributions, hideFeedback ->
                    val items = listing?.items
                    val disabledItems = items?.let { pickerHelper.computeDisabledItems(it, pickerConfig) } ?: emptySet()

                    // flatMapLatest does not clear this combine's last sort value: until the new
                    // location's rules resolve, the retained one belongs to the previous folder.
                    val matchedSort = resolvedSort
                        ?.takeIf { it.locationKey == wsStateInner.currentLocation?.locationId }

                    val canConfirmSelection = pickerHelper.canConfirmSelection(
                        config = pickerConfig,
                        currentLocation = wsStateInner.currentLocation,
                        selectedItems = selectionState.selectedItems,
                        saveAsFilename = saveAsFilename,
                    )

                    val directoryPath = (wsStateInner.currentLocation as? ExplorerLocation.Directory)?.path
                    val sizesScannedAt = directoryPath?.let { sizes?.scanFor(it)?.scannedAt }
                    val isCalculatingSizes = directoryPath?.let { sizes?.isRunning(it) } == true

                    val rawActions = wsStateInner.currentLocation?.let {
                        actionProvider.getActions(
                            location = it,
                            selectionState = selectionState,
                            viewStyle = viewStyle,
                            trashEnabled = recycleBinEnabled,
                            favoriteSelection = favoriteSelection,
                        )
                    } ?: emptyList()

                    val availableActions = pickerHelper.filterActionsForPicker(rawActions, pickerConfig)
                        .map { action ->
                            when (action) {
                                is ExplorerActionBarItem.Common.Filter -> {
                                    val hasActiveFilters = filterState.fileTypeFilter != FileTypeFilter.ALL
                                        || filterState.includePattern.isNotBlank()
                                        || filterState.excludePattern.isNotBlank()

                                    if (hasActiveFilters) action.copy(badge = true) else action
                                }
                                // Badged whenever a rule - saved or tab-local - decides this listing,
                                // and disabled until this location's own rules have resolved.
                                is ExplorerActionBarItem.Common.Sort -> action.copy(
                                    isEnabled = action.isEnabled && matchedSort != null,
                                    badge = matchedSort?.resolution?.winnerKey != null,
                                )
                                is ExplorerActionBarItem.Directory.CalculateSizes -> action.copy(
                                    isEnabled = !isCalculatingSizes,
                                    isAccented = sizesScannedAt != null,
                                )
                                else -> action
                            }
                        }

                    State(
                        currentLocation = wsStateInner.currentLocation,
                        locationId = wsStateInner.currentLocation?.locationId,
                        listingLocationId = listing?.locationId,
                        breadcrumbs = wsStateInner.currentBreadcrumbs ?: emptyList(),
                        items = items,
                        unfilteredItemCount = wsStateInner.currentLocation?.items?.size ?: 0,
                        visibleFileCount = listing?.visibleFileCount ?: 0,
                        visibleDirectoryCount = listing?.visibleDirectoryCount ?: 0,
                        visibleTotalSize = listing?.visibleTotalSize,
                        hiddenCount = listing?.hiddenCount ?: 0,
                        userHiddenIds = listing?.userHiddenIds ?: emptySet(),
                        locationIsEmpty = listing?.locationIsEmpty == true,
                        emptyRecovery = listing?.emptyRecovery,
                        error = wsStateInner.error,
                        isRefreshing = wsStateInner.isRefreshing,
                        refreshId = wsStateInner.refreshId,
                        selectionState = selectionState,
                        viewStyle = viewStyle,
                        canGoBack = wsStateInner.canGoBack,
                        canGoForward = wsStateInner.canGoForward,
                        availableActions = availableActions,
                        dialogState = dialogState.withLiveNetworkItem(wsStateInner.currentLocation?.items),
                        setupRequirements = wsStateInner.currentLocation?.setupRequirements ?: PathRequirements(),
                        filterState = filterState,
                        useRegexPatterns = useRegexPatterns,
                        useBackButtonForNavigation = useBackButtonForNavigation,
                        directOpenEnabled = openFilesOnTap && pickerConfig == null,
                        pickerConfig = pickerConfig,
                        resolvedSort = matchedSort,
                        sortSettings = matchedSort?.resolution?.settings ?: SortSettings(),
                        trashEnabled = recycleBinEnabled,
                        fileOpenActionsEnabled = pickerHelper.allowsFileOpenActions(pickerConfig),
                        networkManagementEnabled = pickerHelper.allowsNetworkManagementActions(pickerConfig),
                        saveAsFilename = saveAsFilename,
                        disabledItems = disabledItems,
                        canConfirmSelection = canConfirmSelection,
                        highlightedItemIds = highlightedItemIds,
                        focusedItemIndex = focusedItemIndex?.let { idx ->
                            items?.let { if (idx < it.size) idx else it.lastIndex.takeIf { it >= 0 } }
                        },
                        favorites = favorites,
                        favoritePaths = favoritesRepo.favoritePaths.value,
                        favoriteSelection = favoriteSelection,
                        showHomeFavoritesSection = pickerConfig == null
                            && wsStateInner.currentLocation is ExplorerLocation.Home
                            && favorites.isNotEmpty(),
                        favoriteFeedback = favoriteFeedback,
                        hideFeedback = hideFeedback,
                        appAttributions = appAttributions,
                        directorySizesScannedAt = sizesScannedAt,
                        isCalculatingSizes = isCalculatingSizes,
                        largestDirectorySize = items
                            ?.asSequence()
                            ?.filterIsInstance<ExplorerItem.RegularDirectory>()
                            ?.mapNotNull { it.computedSize?.bytes }
                            ?.maxOrNull()
                            ?.takeIf { it > 0 },
                    )
                }
            }
        }
    }
        .distinctUntilChanged()
        .asStateFlow()

    val clipboard = chrome.clipboard.asStateFlow()

    val operations = chrome.operations.asStateFlow()

    // Guards the unbrowsable-archive card actions: prevents double-launch and drives the card's
    // busy indication while extract/download is starting or running.
    private val _archiveActionBusy = MutableStateFlow(false)
    val archiveActionBusy: StateFlow<Boolean> get() = _archiveActionBusy

    // Operation dialogs live here rather than in the page: the page and its overlays are siblings,
    // so a `remember` in the page would be a different instance from the one the overlays read.
    private val _operationDialogState = MutableStateFlow<OperationDialogState>(OperationDialogState.None)
    val operationDialogState: StateFlow<OperationDialogState> = _operationDialogState

    private val _cancelOperationConfirmation = MutableStateFlow<Operation.Id?>(null)
    val cancelOperationConfirmation: StateFlow<Operation.Id?> = _cancelOperationConfirmation

    fun showOperationDetails(operationId: Operation.Id) {
        _operationDialogState.value = OperationDialogState.OperationDetails(operationId)
    }

    fun dismissOperationDialog() {
        _operationDialogState.value = OperationDialogState.None
    }

    fun requestCancelOperation(operationId: Operation.Id) {
        _operationDialogState.value = OperationDialogState.None
        _cancelOperationConfirmation.value = operationId
    }

    fun dismissCancelOperationConfirmation() {
        _cancelOperationConfirmation.value = null
    }

    fun navigate(item: ExplorerItem) = navigation.navigate(item)

    fun navigateToPath(path: APath<*>) = navigation.navigateToPath(path)

    fun navigateToEditedPath(currentPath: APath<*>, editedPath: String) =
        navigation.navigateToEditedPath(currentPath, editedPath)

    fun navigate(target: ExplorerNavigation) = navigation.navigate(target)

    fun toggleItemSelection(item: ExplorerItem) = selection.toggle(item)

    fun setSelection(items: Set<ExplorerItem>) = selection.set(items)

    fun onItemClick(item: ExplorerItem) = selection.onItemClick(item)

    fun onItemLongClick(item: ExplorerItem) = selection.onItemLongClick(item)

    fun onItemMoreClick(item: ExplorerItem.File) = navigation.showFileOptions(item)

    fun onFavoriteClick(fav: FavoriteItem) {
        log(tag) { "onFavoriteClick($fav)" }
        // While favorites are being selected, a tap keeps selecting instead of navigating away.
        if (favoritesSelection.selection.value.isNotEmpty()) {
            favoritesSelection.toggle(fav.path)
            return
        }
        when (val s = fav.state) {
            is FavoriteItem.State.Resolving -> {
                // Lookup not yet completed; ignore the tap until resolution finishes.
            }
            is FavoriteItem.State.Unavailable -> launch {
                errorEvents.emit(IllegalStateException(context.getString(R.string.explorer_favorites_unavailable_toast)))
            }
            is FavoriteItem.State.Available -> onItemClick(s.item)
        }
    }

    fun onFavoriteLongClick(fav: FavoriteItem) {
        log(tag) { "onFavoriteLongClick($fav)" }
        favoritesSelection.toggle(fav.path)
    }

    fun onFavoriteFeedbackAction() = favoritesController.onFeedbackAction()

    val smbUpgradeHint: StateFlow<SmbUpgradeHint?> get() = smbLocations.upgradeHint

    fun onSmbUpgradeHintAction() = smbLocations.onUpgradeHintAction()

    fun onFavoriteFeedbackRename() = favoritesController.onFeedbackRename()

    fun onHideFeedbackAction() = hiddenController.onFeedbackAction()

    /** For the file options sheet, which offers Hide or Unhide by whether the file is on the list. */
    val hiddenPaths: StateFlow<HiddenPaths?> get() = hiddenPathsRepo.state

    /** Open the rename dialog pre-filled with the favorite's current label. */
    private fun showFavoriteRenameDialog(path: APath<*>) {
        val currentLabel = favoritesRepo.entries.value
            .firstOrNull { it.path.matches(path) }
            ?.label
        dialogs.show(FavoriteRename(path, currentLabel))
    }

    /** Confirmation of the favorite rename dialog; the path comes from the dialog that is showing. */
    fun onFavoriteRename(label: String?) = launch {
        val dialogState = dialogs.current() as? FavoriteRename ?: return@launch
        log(tag) { "onFavoriteRename(label=${label != null})" }
        dialogs.dismiss()
        favoritesController.setLabel(dialogState.path, label)
    }

    /** Breadcrumb-menu favorite toggle. Reaches any ancestor crumb, not just the listed folder. */
    fun toggleFavorite(path: APath<*>) = favoritesController.toggleCurrent(path)

    fun clearSelection() = selection.clear()

    /** Both selection models at once, for back, Escape and the info bar's clear button. */
    fun clearSelections() {
        selection.clear()
        favoritesSelection.clear()
    }

    fun selectAll() = selection.selectAll()

    fun selectAllFolders() = selection.selectAllFolders()

    fun selectAllFiles() = selection.selectAllFiles()

    // Focus navigation methods (wrap-around math lives in FocusNavigationState)
    fun moveFocusUp() = focus.moveUp()

    fun moveFocusDown() = focus.moveDown()

    fun moveFocusLeft(gridColumns: Int) = focus.moveLeft(gridColumns)

    fun moveFocusRight(gridColumns: Int) = focus.moveRight(gridColumns)

    fun moveFocusToFirst() = focus.moveToFirst()

    fun moveFocusToLast() = focus.moveToLast()

    fun clearFocus() = focus.clear()

    fun deleteFocusedItem(initialPermanentDelete: Boolean = false) = launch {
        val stateSnap = getState()
        val focusedIndex = stateSnap.focusedItemIndex ?: return@launch
        val focusedItem = stateSnap.items?.getOrNull(focusedIndex) as? ExplorerItem.Lookup ?: return@launch
        if (!stateSnap.currentLocation.allowsPathDeletion) return@launch
        // Archive contents are read-only; the keyboard-shortcut path bypasses action-bar gating.
        if (focusedItem.path is ArchivePath) return@launch

        log(tag) { "deleteFocusedItem(initialPermanentDelete=$initialPermanentDelete): ${focusedItem.lookup.name}" }
        dialogEvents.emit(
            ExplorerDialogEvent.ShowDeleteConfirmation(
                items = setOf(focusedItem.lookup.lookedUp),
                initialPermanentDelete = initialPermanentDelete,
            )
        )
    }

    fun permanentDeleteSelectedItems() = launch {
        val stateSnap = getState()
        val selectedItems = selection.selectedItems.value
        if (selectedItems.isEmpty()) return@launch
        if (!stateSnap.currentLocation.allowsPathDeletion) return@launch

        val pathsToDelete = selectedItems
            .filterIsInstance<ExplorerItem.Lookup>()
            // Archive contents are read-only; the Shift+Delete shortcut bypasses action-bar gating.
            .filter { it.path !is ArchivePath }
            .map { it.lookup.lookedUp }
            .toSet()

        if (pathsToDelete.isNotEmpty()) {
            log(tag) { "permanentDeleteSelectedItems(): ${pathsToDelete.size} items" }
            dialogEvents.emit(
                ExplorerDialogEvent.ShowDeleteConfirmation(
                    items = pathsToDelete,
                    initialPermanentDelete = true,
                )
            )
        }
    }

    fun onRecalculateSizes() = launch {
        log(tag) { "onRecalculateSizes()" }
        dialogs.dismiss()
        val directory = getState().currentLocation as? ExplorerLocation.Directory ?: return@launch
        getWorkspace().calculateSizes(directory.path)
    }

    /**
     * Throws the sizes away and puts the folder's previous sort back.
     *
     * The scan that covers this folder may be rooted at an ancestor - that root is what carries the
     * sizes and the remembered sort, so it is what is discarded here.
     */
    fun onDiscardSizes() = launch {
        log(tag) { "onDiscardSizes()" }
        dialogs.dismiss()
        val directory = getState().currentLocation as? ExplorerLocation.Directory ?: return@launch
        val workspace = getWorkspace()
        val scanRoot = workspace.directorySizes.snapshot.value.scanFor(directory.path)?.root ?: return@launch
        val restore = workspace.directorySizes.discard(scanRoot) ?: return@launch

        val key = scanRoot.sortPathKey()
        val previousRule = restore.previousRule
        tabSortStore.update(id) {
            it.copy(
                rules = if (previousRule == null) it.rules - key else it.rules + (key to previousRule),
            )
        }
    }

    private fun switchToSizeSort(workspace: ExplorerWorkspace, root: APath<*>) {
        val key = root.sortPathKey()
        workspace.directorySizes.recordSortSwitch(root, viewSettings.tabOverrides.value.rules[key])
        log(tag) { "switchToSizeSort(): ${root.path}" }
        tabSortStore.update(id) {
            it.copy(
                rules = it.rules + (
                    key to TabSortRule(
                        settings = SortSettings(mode = SortSettings.Mode.SIZE, reversed = true),
                        subtree = true,
                        path = json.encodeToString(PolymorphicSerializer(APath::class), root),
                    )
                    ),
            )
        }
    }

    fun executeAction(action: ExplorerActionBarItem) = launch {
        log(tag) { "executeAction(${action::class.simpleName})" }
        val stateSnap = getState()
        if (stateSnap.items == null) return@launch

        // File actions come from bottom sheets - always dismiss first
        if (action is ExplorerActionBarItem.File) {
            dismissDialog()
        }

        when (action) {
            is ExplorerActionBarItem.Directory.Create -> {
                dialogEvents.emit(ExplorerDialogEvent.ShowCreateItem)
            }
            is ExplorerActionBarItem.Directory.Rename -> {
                val item = stateSnap.selectionState.selectedItems.single() as ExplorerItem.Lookup
                val event = ExplorerDialogEvent.ShowRename(
                    item = item.lookup.lookedUp,
                )
                dialogEvents.emit(event)
            }
            is ExplorerActionBarItem.Directory.Copy -> {
                log(tag) { "copySelectedItems(): ${selection.selectedItems.value.size} items" }
                val selected = selection.selectedItems.value
                if (selected.isEmpty()) return@launch
                val clip = ClipboardClip.Paths(
                    mode = ClipboardClip.Paths.Mode.COPY,
                    origin = getWorkspace().id,
                    paths = selected
                        .filterIsInstance<ExplorerItem.Lookup>()
                        .map { it.lookup },
                )
                clipboardRepo.add(clip)
                clearSelection()
            }
            is ExplorerActionBarItem.Directory.Cut -> {
                log(tag) { "cutSelectedItems(): ${selection.selectedItems.value.size} items" }
                val selected = selection.selectedItems.value
                if (selected.isEmpty()) return@launch
                val clip = ClipboardClip.Paths(
                    mode = ClipboardClip.Paths.Mode.CUT,
                    origin = getWorkspace().id,
                    paths = selected
                        .filterIsInstance<ExplorerItem.Lookup>()
                        .map { it.lookup },
                )
                clipboardRepo.add(clip)
                clearSelection()
            }
            is ExplorerActionBarItem.Directory.Delete -> {
                log(tag) { "deleteSelectedItems(): ${selection.selectedItems.value.size} items" }
                val selectedItems = selection.selectedItems.value
                if (selectedItems.isNotEmpty()) {
                    if (stateSnap.currentLocation.allowsPathDeletion) {
                        val pathsToDelete = selectedItems
                            .filterIsInstance<ExplorerItem.Lookup>()
                            .map { it.lookup.lookedUp }
                            .toSet()

                        if (pathsToDelete.isNotEmpty()) {
                            if (shouldSkipDeleteConfirmation(pathsToDelete, permanentRequested = false)) {
                                // Cleared before the submit, which suspends until the trash move is
                                // done: a second tap meanwhile would submit the same items again.
                                clearSelection()
                                onDeleteConfirmed(pathsToDelete, forcePermDelete = false)
                            } else {
                                dialogEvents.emit(ExplorerDialogEvent.ShowDeleteConfirmation(pathsToDelete))
                            }
                        }
                    }
                }
            }
            is ExplorerActionBarItem.Directory.Compress -> {
                val currentLocation = getState().currentLocation as? ExplorerLocation.Directory ?: return@launch
                val sources = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.Lookup>()
                    .map { it.lookup.lookedUp }
                    .toSet()
                if (sources.isEmpty()) return@launch
                val suggestedName = sources.singleOrNull()?.name ?: currentLocation.path.name
                val defaults = explorerSettings.compressDefaults.value()
                dialogs.show(
                    CompressOptions(
                        sources = sources,
                        destinationDir = currentLocation.path,
                        suggestedName = suggestedName.ifEmpty { "archive" },
                        defaultFormat = defaults.format,
                        defaultPreset = defaults.level,
                    )
                )
            }
            is ExplorerActionBarItem.Directory.Extract -> {
                val archives = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.RegularFile>()
                    .map { it.lookup.lookedUp }
                clearSelection()
                extractArchives(archives)
            }
            is ExplorerActionBarItem.Directory.Share -> {
                log(tag) { "shareSelectedItems(): ${selection.selectedItems.value.size} items" }

                val selectedFiles = selection.selectedItems.value.filterIsInstance<ExplorerItem.File>()
                if (selectedFiles.isEmpty()) {
                    log(tag, WARN) { "No files selected for sharing (directories cannot be shared)" }
                    return@launch
                }

                val shareItems = selectedFiles.map { file ->
                    object : ShareIntentUseCase.Item {
                        override val path = file.lookup.lookedUp
                        override val mimeType = file.mimeType.rawType
                        override val displayName = file.lookup.name
                    }
                }

                val chooserTitle = if (selectedFiles.size == 1) {
                    context.getString(
                        eu.darken.butler.common.R.string.general_share_single_title,
                        selectedFiles.first().lookup.name
                    )
                } else {
                    context.resources.getQuantityString(
                        eu.darken.butler.common.R.plurals.general_share_multiple_title,
                        selectedFiles.size,
                        selectedFiles.size
                    )
                }

                val success = shareIntentUseCase.shareWithChooser(shareItems, chooserTitle)
                if (!success) {
                    errorEvents.emit(Exception("Failed to share ${selectedFiles.size} files"))
                }
            }
            is ExplorerActionBarItem.Directory.SelectAll -> {
                selection.set(stateSnap.selectionState.selectableItems)
            }
            is ExplorerActionBarItem.Directory.DeselectAll -> {
                selection.clear()
            }
            is ExplorerActionBarItem.Directory.OpenSelection -> openSelection.showChooser()
            is ExplorerActionBarItem.Common.Sort -> {
                // No sheet while the location's rules are still resolving: it would edit stale ones
                buildSortOptionsState(stateSnap)?.let { dialogs.show(it) }
            }
            is ExplorerActionBarItem.Common.Filter -> {
                val filterState = viewSettings.filterState.value
                dialogs.show(
                    FilterOptions(
                        includePattern = filterState.includePattern,
                        excludePattern = filterState.excludePattern,
                        fileTypeFilter = filterState.fileTypeFilter,
                        useRegexPatterns = cachedUseRegexPatterns,
                    )
                )
            }
            is ExplorerActionBarItem.Common.ViewOptions -> {
                dialogs.show(ExplorerDialogState.EditViewStyle)
            }
            is ExplorerActionBarItem.Common.Refresh -> {
                if (selection.selectedItems.value.isNotEmpty()) {
                    log(tag) { "Refresh ignored, selection is active" }
                    return@launch
                }
                navigation.refresh()
            }
            is ExplorerActionBarItem.Directory.CalculateSizes -> {
                val directory = stateSnap.currentLocation as? ExplorerLocation.Directory ?: return@launch
                val workspace = getWorkspace()
                val scan = workspace.directorySizes.snapshot.value.scanFor(directory.path)
                if (scan != null) {
                    dialogs.show(
                        ExplorerDialogState.CalculatedSizes(
                            root = scan.root,
                            scannedAt = scan.scannedAt,
                            directoryCount = scan.sizes.size,
                            errorCount = scan.errorCount,
                            problems = scan.problems,
                            estimate = scan.estimate,
                            estimateFailure = scan.estimateFailure,
                        )
                    )
                } else {
                    workspace.calculateSizes(directory.path)
                }
            }
            is ExplorerActionBarItem.Common.AddToFavorites -> {
                favoritesController.addAll(action.items)
                clearSelection()
            }
            is ExplorerActionBarItem.Common.RemoveFromFavorites -> {
                favoritesController.removeAll(action.items)
                clearSelections()
            }
            is ExplorerActionBarItem.Common.RenameFavorite -> {
                showFavoriteRenameDialog(action.path)
            }
            is ExplorerActionBarItem.Directory.ToggleFavoriteCurrent -> {
                favoritesController.toggleCurrent(action.path)
            }
            is ExplorerActionBarItem.Common.HidePaths -> {
                // The sheet closes right away; the selection only once the paths are stored, so a
                // free user coming back from the upgrade screen still has it.
                if (dialogs.current() is FileOptions) dismissDialog()
                hiddenController.hide(action.items, onHidden = ::clearSelection)
            }
            is ExplorerActionBarItem.Common.UnhidePaths -> {
                if (dialogs.current() is FileOptions) dismissDialog()
                hiddenController.unhide(action.items)
                clearSelection()
            }
            is ExplorerActionBarItem.Common.Info -> {
                log(tag) { "showInfo(): ${selection.selectedItems.value.size} items selected" }

                // Only show info when items are selected
                if (selection.selectedItems.value.isNotEmpty()) {
                    val selectedItems = selection.selectedItems.value.toList()

                    // The display list lags behind metadata-only refreshes, resolve against the raw location items
                    val infoContext = itemInfoCalculator.calculateInfo(selectedItems, stateSnap.currentLocation?.items)
                    infoContext?.let { dialogs.show(ItemInfo(it)) }
                }
            }
            is ExplorerActionBarItem.Common.Rename -> {
                dismissDialog()
                // Archive contents are read-only; the F2 shortcut bypasses action-bar gating.
                if (action.item.path is ArchivePath || stateSnap.currentLocation.hasFixedEntries) return@launch
                val event = ExplorerDialogEvent.ShowRename(
                    item = action.item.lookup.lookedUp,
                )
                dialogEvents.emit(event)
            }
            is ExplorerActionBarItem.Device.AddLocation -> {
                showAddStorageSheet()
            }
            is ExplorerActionBarItem.Device.RemoveLocation -> {
                log(tag) { "removeDeviceStorageLocation(): ${selection.selectedItems.value.size} items" }
                val selectedItems = selection.selectedItems.value
                if (selectedItems.isNotEmpty()) {
                    val selectedSAFItems = selectedItems
                        .filterIsInstance<ExplorerItem.Storage.SAF>()

                    if (selectedSAFItems.isNotEmpty()) {
                        dialogs.show(RemoveLocationConfirmation(selectedSAFItems))
                    }
                }
            }
            is ExplorerActionBarItem.Device.RenameLocation -> {
                log(tag) { "renameDeviceStorageLocation()" }
                val selectedItem = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.Storage.SAF>()
                    .single()

                dialogs.show(
                    LocationStorageName(
                        locationId = selectedItem.location.id,
                        currentName = selectedItem.location.userLabel,
                    )
                )
            }
            is ExplorerActionBarItem.Network.AddLocation -> {
                networkLocations.showAddChooser()
            }
            is ExplorerActionBarItem.Network.EditLocation -> {
                val selectedItem = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.Storage.Network>()
                    .single()
                when (val location = selectedItem.location) {
                    is NetworkLocation.Smb -> smbLocations.showEditForm(location.id)
                    is NetworkLocation.Sftp -> sftpLocations.showEditForm(location.id)
                    is NetworkLocation.WebDav -> webDavLocations.showEditForm(location.id)
                }
            }
            is ExplorerActionBarItem.Network.RemoveLocation -> {
                val selectedItems = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.Storage.Network>()
                if (selectedItems.isNotEmpty()) networkLocations.showRemoveConfirmation(selectedItems)
            }
            is ExplorerActionBarItem.Network.DisconnectLocation -> {
                val selectedItems = selection.selectedItems.value
                    .filterIsInstance<ExplorerItem.Storage.Network>()
                if (selectedItems.isNotEmpty()) networkLocations.showDisconnectConfirmation(selectedItems)
            }
            is ExplorerActionBarItem.Trash.SelectAll -> {
                selection.set(stateSnap.selectionState.selectableItems)
            }
            is ExplorerActionBarItem.Trash.Restore -> {
                dismissDialog()
                trash.restoreRoot(action.items)
            }
            is ExplorerActionBarItem.Trash.DeletePermanently -> {
                dismissDialog()
                trash.deleteRootPermanently(action.items)
            }
            is ExplorerActionBarItem.Trash.EmptyBin -> {
                log(tag) { "Showing empty trash confirmation" }
                dialogs.show(EmptyTrashConfirmation)
            }
            is ExplorerActionBarItem.TrashNested.SelectAll -> {
                selection.set(stateSnap.selectionState.selectableItems)
            }
            is ExplorerActionBarItem.TrashNested.Restore -> {
                dismissDialog()
                trash.restoreNested(action.items)
            }
            is ExplorerActionBarItem.TrashNested.DeletePermanently -> {
                dismissDialog()
                trash.deleteNestedPermanently(action.items)
            }
            is ExplorerActionBarItem.File.Open -> openFileInPlace(action.item)
            is ExplorerActionBarItem.File.OpenInTab -> {
                try {
                    openFile(item = action.item, asDrillDown = false)
                } catch (e: Exception) {
                    log(tag, ERROR) { "Failed to open ${action.item.lookup.name}: ${e.asLog()}" }
                    errorEvents.emit(e)
                }
            }
            is ExplorerActionBarItem.File.OpenInEditor -> {
                try {
                    // createAndFocus, like File.Open: one path for both rows, and it already handles
                    // AlreadyOpen by focusing the tab that has the file.
                    workspaceRemote.createAndFocus(
                        type = Workspace.Type.EDITOR,
                        arguments = EditorArguments.Default(filePath = action.item.lookup.lookedUp),
                        sourceWorkspaceId = id,
                    )
                } catch (e: Exception) {
                    log(tag, ERROR) { "Failed to create editor workspace: ${e.asLog()}" }
                    errorEvents.emit(e)
                }
            }
            is ExplorerActionBarItem.File.OpenWith -> {
                val launched = fileIntentHelper.openFileWith(
                    item = action.item,
                    chooserTitle = context.getString(
                        eu.darken.butler.workspace.R.string.workspace_open_with_chooser_title
                    ),
                )
                if (!launched) {
                    log(tag, WARN) { "No other app found to open file: ${action.item.lookup.name}" }
                    errorEvents.emit(NoAppForFileException(action.item.lookup.name))
                }
            }
            is ExplorerActionBarItem.File.Share -> {
                val shareItem = object : ShareIntentUseCase.Item {
                    override val path = action.item.lookup.lookedUp
                    override val mimeType = action.item.mimeType.rawType
                    override val displayName = action.item.lookup.name
                }
                val chooserTitle = context.getString(
                    eu.darken.butler.common.R.string.general_share_single_title,
                    action.item.lookup.name
                )
                val success = shareIntentUseCase.shareWithChooser(listOf(shareItem), chooserTitle)
                if (!success) {
                    errorEvents.emit(Exception("Failed to share file: ${action.item.lookup.name}"))
                }
            }
            is ExplorerActionBarItem.File.Copy -> {
                val clip = ClipboardClip.Paths(
                    mode = ClipboardClip.Paths.Mode.COPY,
                    origin = getWorkspace().id,
                    paths = listOf(action.item.lookup),
                )
                clipboardRepo.add(clip)
            }
            is ExplorerActionBarItem.File.Cut -> {
                val clip = ClipboardClip.Paths(
                    mode = ClipboardClip.Paths.Mode.CUT,
                    origin = getWorkspace().id,
                    paths = listOf(action.item.lookup),
                )
                clipboardRepo.add(clip)
            }
            is ExplorerActionBarItem.File.Delete -> {
                dialogEvents.emit(
                    ExplorerDialogEvent.ShowDeleteConfirmation(
                        items = setOf(action.item.lookup.lookedUp)
                    )
                )
            }
            is ExplorerActionBarItem.File.ShowInFolder -> {
                navigation.showInFolder(action.item.lookup.lookedUp)
            }
            is ExplorerActionBarItem.File.ShowProperties -> {
                val infoContext = ItemInfo.InfoContext.SingleFile(action.item)
                dialogs.show(ItemInfo(infoContext))
            }
            is ExplorerActionBarItem.File.Extract -> {
                extractArchives(listOf(action.item.lookup.lookedUp))
            }
            is ExplorerActionBarItem.File.Install -> {
                installPackage(action.item.lookup.lookedUp)
            }
        }
    }

    /** Installs an APK or app bundle. */
    private suspend fun installPackage(path: APath<*>) {
        try {
            val result = appInstallLauncher.launch(
                path = path,
                origin = Operation.Metadata.Origin.Explorer(id),
                collectorScope = vmScope,
                onObbFailed = { reason ->
                    toastEvents.emit(WorkspaceR.string.workspace_install_obb_failed.toCaString(reason))
                },
            )
            if (result is AppInstallLauncher.Result.UnknownSourcesRequired) {
                toastEvents.emit(WorkspaceR.string.workspace_install_unknown_sources_required.toCaString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(tag, ERROR) { "installPackage($path) failed: ${e.asLog()}" }
            errorEvents.emit(e)
        }
    }

    /** Extracts each archive into a subfolder beside itself (its parent directory). */
    private suspend fun extractArchives(archives: List<APath<*>>) {
        archives.forEach { archive ->
            val destinationDir = archive.parent ?: return@forEach
            val completed = getWorkspace().execute(
                ExplorerCommand.Extract(archive = archive, destinationDir = destinationDir, entries = null)
            )
            extractReveal(completed, destinationDir, destinationArrived = true)?.let { reveal ->
                revealItems(
                    paths = listOf(reveal.path),
                    destination = reveal.destination,
                    awaitDestinationLoad = reveal.awaitDestinationLoad,
                )
            }
        }
    }

    /**
     * "Extract archive" from the unbrowsable-archive error card. Leaves the broken [ArchivePath]
     * target first and waits (bounded) until the workspace actually shows the parent directory -
     * navigate() only enqueues, and a reveal against the stale location would be lost.
     */
    fun extractUnbrowsableArchive(container: APath<*>) = launch {
        if (!_archiveActionBusy.compareAndSet(expect = false, update = true)) return@launch
        try {
            log(tag, INFO) { "extractUnbrowsableArchive($container)" }
            val destinationDir = container.parent
                ?: throw WriteException("Archive has no parent directory", container)
            getWorkspace().navigate(ExplorerNavigation.Target.Directory(destinationDir))
            val arrived = withTimeoutOrNull(NAVIGATION_AWAIT_MS) {
                state.filterNotNull().first { current ->
                    (current.currentLocation as? ExplorerLocation.Directory)?.path == destinationDir
                }
            }
            if (arrived == null) log(tag, WARN) { "Timed out waiting for navigation to $destinationDir" }
            val completed = getWorkspace().execute(
                ExplorerCommand.Extract(archive = container, destinationDir = destinationDir, entries = null),
            )
            extractReveal(completed, destinationDir, destinationArrived = arrived != null)?.let { reveal ->
                revealItems(
                    paths = listOf(reveal.path),
                    destination = reveal.destination,
                    awaitDestinationLoad = reveal.awaitDestinationLoad,
                )
            }
        } finally {
            _archiveActionBusy.value = false
        }
    }

    /**
     * "Download local copy" from the unbrowsable-archive error card: explicit copy to the local
     * Downloads folder, then browse straight into the copy - that is the promise of the action.
     */
    fun downloadArchiveCopy(container: APath<*>) = launch {
        if (!_archiveActionBusy.compareAndSet(expect = false, update = true)) return@launch
        try {
            log(tag, INFO) { "downloadArchiveCopy($container)" }
            val destinationDir = storageEnvironment.downloadsDirectory
                ?: throw WriteException("No local downloads directory available")
            val completed = getWorkspace().execute(
                ExplorerCommand.DownloadLocalCopy(source = container, destinationDir = destinationDir),
            )
            if (completed.error == null) {
                (completed.report as? Operation.Report.Paths)?.affectedPaths?.firstOrNull()?.path?.let { copied ->
                    getWorkspace().navigate(
                        ExplorerNavigation.Target.Directory(ArchivePath(container = copied, segments = emptyList())),
                    )
                }
            }
        } finally {
            _archiveActionBusy.value = false
        }
    }

    fun onCompressConfirmed(
        sources: Set<APath<*>>,
        destinationDir: APath<*>,
        archiveName: String,
        format: ArchiveFormat,
        preset: CompressionPreset,
        password: String?,
    ) = launch {
        log(tag) { "onCompressConfirmed($archiveName, $format, $preset)" }
        dismissDialog()
        runCatching {
            explorerSettings.compressDefaults.value(ArchiveCompressionDefaults(format = format, level = preset))
        }.onFailure { log(tag, WARN) { "Failed to persist compress defaults: ${it.asLog()}" } }

        val baseName = archiveName.trim()
        val fullName = when (ArchiveFormat.fromFileName(baseName)) {
            // Name already carries a matching extension (canonical or alias like .tgz) - keep it.
            format -> baseName
            // No archive extension: append the format's.
            null -> "$baseName.${format.displayExtension}"
            // Mismatched archive extension (e.g. leftover after switching formats): swap it.
            else -> "${ArchiveFormat.stemOf(baseName)}.${format.displayExtension}"
        }
        clearSelection()

        val command = ExplorerCommand.Compress(
            sources = sources,
            destinationDir = destinationDir,
            archiveName = fullName,
            format = format,
            options = ExplorerCommand.Compress.Options(
                preset = preset,
                password = password?.takeIf { it.isNotBlank() }?.toCharArray(),
            ),
        )

        // Best-effort pre-check for the overwrite prompt. If it can't tell (error), we proceed
        // without the prompt; the operation's own commit guard still refuses to overwrite an
        // existing archive that wasn't confirmed, so no silent data loss.
        val outputExists = runCatching {
            gatewaySwitch.exists(destinationDir.child(fullName))
        }.getOrDefault(false)
        if (outputExists) {
            dialogs.show(CompressOverwriteConfirmation(pending = command))
        } else {
            executeCompress(command)
        }
    }

    fun onCompressOverwriteConfirmed(pending: ExplorerCommand.Compress) = launch {
        log(tag) { "onCompressOverwriteConfirmed(${pending.archiveName})" }
        dismissDialog()
        executeCompress(pending.copy(overwriteConfirmed = true))
    }

    fun onCompressOverwriteCancelled(pending: ExplorerCommand.Compress) = launch {
        log(tag) { "onCompressOverwriteCancelled(${pending.archiveName})" }
        // The command never runs, so nothing else will wipe its password.
        pending.options.password?.fill(Char(0))
        dismissDialog()
    }

    private suspend fun executeCompress(command: ExplorerCommand.Compress) {
        val completed = getWorkspace().execute(command)
        if (completed.error == null) {
            (completed.report as? Operation.Report.Paths)?.affectedPaths?.map { it.path }?.let { revealItems(it) }
        }
    }

    // File action handlers
    /**
     * Routes a single file to the workspace type that fits it - the same classification the
     * multi-select path uses, so a text file reaches the Editor instead of a Viewer that can only
     * say it does not support the type.
     *
     * [asDrillDown] only affects the Viewer: it is the one target whose whole content is this file,
     * so it can live as an overlay in this pane. The Editor always opens as a tab of its own.
     */
    private suspend fun openFile(item: ExplorerItem.File, asDrillDown: Boolean) {
        val request = openInNewTabsUseCase.createRequest(
            item = OpenInNewTabsUseCase.Item.File(
                path = item.lookup.lookedUp,
                isText = TextFileDetector.isTextFile(item.mimeType),
            ),
            createExplorerArguments = { ExplorerArguments.Default(startPath = it) },
            createViewerArguments = {
                ViewerArguments.Default(
                    filePath = it,
                    callerWorkspaceId = if (asDrillDown) id else null,
                    listingSourceId = id,
                )
            },
        )
        workspaceRemote.createAndFocus(
            type = request.type,
            arguments = request.arguments,
            sourceWorkspaceId = id,
        )
    }

    private suspend fun openFileInPlace(item: ExplorerItem.File) {
        try {
            // The viewer opens as a drill-down of this workspace: an overlay in the same pane that
            // returns here on back.
            openFile(item = item, asDrillDown = true)
        } catch (e: Exception) {
            log(tag, ERROR) { "Failed to open ${item.lookup.name}: ${e.asLog()}" }
            errorEvents.emit(e)
        }
    }

    private suspend fun orderSelection(selected: Collection<ExplorerItem>): List<ExplorerItem> {
        val stateSnap = getState()
        val location = stateSnap.currentLocation
        val resolvedSort = stateSnap.resolvedSort
        val sortForDisplay: ((List<ExplorerItem>) -> List<ExplorerItem>)? =
            if (location != null && resolvedSort != null) {
                { items ->
                    itemSorter.sortItemsFor(location, items, resolvedSort.resolution.settings)
                        .let { applyFavoritePriority(it, location, stateSnap.pickerConfig, stateSnap.favoritePaths) }
                }
            } else {
                null
            }
        return orderSelectionForDisplay(
            selected = selected,
            rawItems = location?.items,
            displayed = stateSnap.items.takeIf { stateSnap.listingLocationId == location?.locationId },
            sortForDisplay = sortForDisplay,
        )
    }

    fun onOpenSelectionMode(dialogState: ExplorerDialogState.OpenSelection, mode: OpenSelectionMode) =
        openSelection.onModeSelected(dialogState, mode)

    fun dismissDialog() = dialogs.dismiss()

    fun onCreateItem(result: CreateItemResult) = launch {
        log(tag) { "onCreateItem($result)" }
        dialogs.dismiss()

        val currentLocation = getState().currentLocation
        if (currentLocation is ExplorerLocation.Directory) {
            val command = when (result.type) {
                CreateItemType.FOLDER -> ExplorerCommand.Create(
                    parentPath = currentLocation.path,
                    name = result.name,
                    type = ExplorerCommand.Create.Type.DIRECTORY,
                )
                CreateItemType.FILE -> ExplorerCommand.Create(
                    parentPath = currentLocation.path,
                    name = result.name,
                    type = ExplorerCommand.Create.Type.FILE,
                )
            }

            val completed = getWorkspace().execute(command)

            // Reveal the newly created item on success
            if (completed.error == null) {
                val createdPath = (completed.report as? Operation.Report.Paths)?.affectedPaths
                    ?.firstOrNull { it.change == Operation.Report.Paths.PathChange.Change.ADDED }
                    ?.path
                createdPath?.let { revealItems(listOf(it)) }
            }
        }
    }

    private suspend fun shouldSkipDeleteConfirmation(items: Set<APath<*>>, permanentRequested: Boolean): Boolean {
        val skips = skipsDeleteConfirmation(
            targets = items,
            permanentRequested = permanentRequested,
            trashEnabled = trashSettings.enabled.value(),
            confirmTrashMove = trashSettings.confirmTrashMove.value(),
        )
        if (skips) log(tag) { "Moving ${items.size} items to the trash without confirmation" }
        return skips
    }

    fun onDeleteConfirmed(items: Set<APath<*>>, forcePermDelete: Boolean = false) = launch {
        log(tag) { "onDeleteConfirmed($items, forcePermDelete=$forcePermDelete)" }
        dialogs.dismiss()

        if (items.isNotEmpty()) {
            getWorkspace().execute(
                ExplorerCommand.Delete(
                    targets = items,
                    options = ExplorerCommand.Delete.Options(forcePermDelete = forcePermDelete),
                )
            )
            clearSelection()
        }
    }

    fun onRemoveLocationConfirmed() {
        val items = (dialogs.current() as? ExplorerDialogState.RemoveLocationConfirmation)?.items ?: return
        val networkItems = items.filterIsInstance<ExplorerItem.Storage.Network>()
        if (networkItems.isNotEmpty()) {
            networkLocations.onRemoveConfirmed(networkItems)
        } else {
            safLocations.onRemoveLocationConfirmed()
        }
    }

    fun onDisconnectLocationConfirmed() {
        val items = (dialogs.current() as? ExplorerDialogState.DisconnectLocationConfirmation)?.items ?: return
        networkLocations.onDisconnectConfirmed(items)
    }

    fun onSmbLocationFormSubmit(input: SmbLocationFormInput) = smbLocations.onFormSubmit(input)

    fun onSmbLocationFormSubmitAsNew(input: SmbLocationFormInput) = smbLocations.onFormSubmitAsNew(input)

    fun onNetworkProtocolChosen(protocol: NetworkProtocol) {
        log(tag) { "onNetworkProtocolChosen($protocol)" }
        if (!dialogs.dismissIfCurrent(ExplorerDialogState.NetworkProtocolChooser)) return
        when (protocol) {
            NetworkProtocol.SMB -> smbLocations.showAddForm()
            NetworkProtocol.SFTP -> sftpLocations.showAddForm()
            NetworkProtocol.WEBDAV -> webDavLocations.showAddForm()
        }
    }

    fun onSftpLocationFormSubmit(input: SftpLocationFormInput) = sftpLocations.onFormSubmit(input)

    fun onSftpLocationFormSubmitAsNew(input: SftpLocationFormInput) = sftpLocations.onFormSubmitAsNew(input)

    fun onPickSftpKeyFile() = sftpLocations.pickKeyFile()

    fun onSftpUnlock(dialogId: Uuid, passphrase: String) = sftpLocations.onUnlock(dialogId, passphrase.toCharArray())

    fun onSftpUnlockEditServer(dialogId: Uuid) = sftpLocations.onUnlockEditServer(dialogId)

    fun onSftpHostKeyAccepted(confirmationId: Uuid, input: SftpLocationFormInput) =
        sftpLocations.onHostKeyAccepted(confirmationId, input)

    fun onSftpHostKeyRejected(confirmationId: Uuid) = sftpLocations.onHostKeyRejected(confirmationId)

    fun onSftpRetrustAccepted(confirmationId: Uuid) = sftpLocations.onRetrustAccepted(confirmationId)

    fun onSftpRetrustRejected(confirmationId: Uuid) = sftpLocations.onRetrustRejected(confirmationId)

    fun onReviewSftpHostKeyChange(change: SftpHostKeyChangedException) = sftpLocations.reviewHostKeyChange(change)

    fun onWebDavLocationFormSubmit(input: WebDavLocationFormInput) = webDavLocations.onFormSubmit(input)

    fun onWebDavLocationFormSubmitAsNew(input: WebDavLocationFormInput) =
        webDavLocations.onFormSubmitAsNew(input)

    fun onWebDavCertificateAccepted(confirmationId: Uuid, input: WebDavLocationFormInput) =
        webDavLocations.onCertificateAccepted(confirmationId, input)

    fun onWebDavCertificateRejected(confirmationId: Uuid) = webDavLocations.onCertificateRejected(confirmationId)

    fun onWebDavRetrustAccepted(confirmationId: Uuid) = webDavLocations.onRetrustAccepted(confirmationId)

    fun onWebDavRetrustRejected(confirmationId: Uuid) = webDavLocations.onRetrustRejected(confirmationId)

    fun onReviewWebDavCertificate(problem: WebDavCertificateException) =
        webDavLocations.reviewCertificateProblem(problem)

    suspend fun onRevealSmbFormPassword(form: ExplorerDialogState.SmbLocationForm): RevealedPassword? =
        withContext(dispatchers.IO) {
            smbLocations.revealPassword(form)
        }

    /**
     * Puts the stored password of an open network info sheet on screen. SMB only: the SFTP sheet
     * offers no reveal action, and an SFTP id finds no SMB location here.
     *
     * The [CharArray] the vault hands over is zeroed again right away, but what reaches the sheet is
     * an immutable String, so hiding it again and dismissing the sheet can only drop the live
     * reference - earlier flow emissions and Compose snapshots may hold it until they are collected.
     * That is why this never travels through SavedStateHandle or any other serialization path.
     */
    fun onRevealNetworkPassword(locationId: Uuid) {
        log(tag) { "onRevealNetworkPassword($locationId)" }
        val sheetInstanceId = openNetworkSheet(locationId)?.sheetInstanceId ?: return
        networkRevealJob?.cancel()
        dialogs.updateSingleNetwork(locationId, sheetInstanceId) { it.copy(isRevealing = true) }
        networkRevealJob = vmScope.launch {
            val revealed = try {
                val location = smbLocationManager.get(locationId)
                location?.let {
                    withContext(dispatchers.IO) {
                        val credential = smbCredentialStore.resolve(it)
                        try {
                            RevealedPassword(String(credential.password))
                        } finally {
                            credential.wipe()
                        }
                    }
                }
            } catch (e: CancellationException) {
                // The sheet this belonged to has moved on, and its button went with it.
                throw e
            } catch (e: SmbCredentialUnavailableException) {
                // No toast: the field itself already states that the vault has nothing to produce.
                log(tag, WARN) { "onRevealNetworkPassword(): Nothing to reveal: ${e.asLog()}" }
                null
            } catch (e: Exception) {
                // An unusable keystore key - a changed screen lock - or a failed read, while the
                // field still says the password is there. That needs saying, unlike the case above.
                log(tag, ERROR) { "onRevealNetworkPassword(): Failed to reveal: ${e.asLog()}" }
                errorEvents.emit(e)
                null
            }
            dialogs.updateSingleNetwork(locationId, sheetInstanceId) {
                it.copy(revealed = revealed, isRevealing = false)
            }
        }
    }

    /**
     * Reads how full the share is, for an open info sheet only. Started from the sheet watcher,
     * which has already ended whatever the sheet before it was loading.
     *
     * This is the one place that spends an authenticated session on a location the user merely
     * looked at; drawing the Network list still costs no login attempt. Skipped entirely when there
     * is nothing to sign in with or nothing to reach, so no field appears for it.
     */
    private fun loadNetworkCapacity(sheet: ItemInfo.InfoContext.SingleNetwork, items: List<ExplorerItem>?) {
        val locationId = sheet.locationId
        val sheetInstanceId = sheet.sheetInstanceId
        val item = items
            ?.filterIsInstance<ExplorerItem.Storage.Network>()
            ?.firstOrNull { it.location.id == locationId }
            ?: return
        if (item.credentials != NetworkCredentialAvailability.AVAILABLE) return
        if (item.endpoint.reachability == NetworkEndpointState.Reachability.UNREACHABLE) return

        log(tag) { "loadNetworkCapacity($locationId)" }
        dialogs.updateSingleNetwork(locationId, sheetInstanceId) {
            it.copy(capacity = SingleNetworkCapacity.Loading)
        }
        networkCapacityJob = vmScope.launch {
            val capacity = try {
                val fileSystem = withContext(dispatchers.IO) {
                    // Same bracket a directory load uses: without an active lease on the gateway the
                    // network gateway's resource never opens, and the session this read logs in is left
                    // to the pool's idle sweep instead of being closed when the read is done.
                    gatewaySwitch.useRes {
                        gatewaySwitch.getFileSystem(item.target.path)
                    }
                }
                val total = fileSystem.totalSpace
                val free = fileSystem.freeSpace
                if (total != null && free != null) {
                    SingleNetworkCapacity.Data(totalBytes = total, freeBytes = free)
                } else {
                    SingleNetworkCapacity.Unavailable
                }
            } catch (e: CancellationException) {
                // A cancelled read must not publish anything: the sheet it belonged to has moved on.
                throw e
            } catch (e: Exception) {
                log(tag, WARN) { "loadNetworkCapacity($locationId) failed: ${e.asLog()}" }
                SingleNetworkCapacity.Unavailable
            }
            dialogs.updateSingleNetwork(locationId, sheetInstanceId) { it.copy(capacity = capacity) }
        }
    }

    fun onHideNetworkPassword(locationId: Uuid) {
        log(tag) { "onHideNetworkPassword($locationId)" }
        val sheetInstanceId = openNetworkSheet(locationId)?.sheetInstanceId ?: return
        networkRevealJob?.cancel()
        networkRevealJob = null
        dialogs.updateSingleNetwork(locationId, sheetInstanceId) {
            it.copy(revealed = null, isRevealing = false)
        }
    }

    /**
     * The network info sheet showing right now, if it is the one for [locationId].
     *
     * Its sheet instance id is what every later write has to carry: dismissing and reopening the
     * same share are two sheets, and the first one's password must not land on the second.
     */
    private fun openNetworkSheet(locationId: Uuid): ItemInfo.InfoContext.SingleNetwork? =
        ((dialogs.current() as? ItemInfo)?.context as? ItemInfo.InfoContext.SingleNetwork)
            ?.takeIf { it.locationId == locationId }

    /**
     * The system had no activity to handle our SAF picker intent (DocumentsUI disabled or missing).
     *
     * Clears the staged grant as well: without it the next picker result would be auto-labeled for a
     * request that never reached a picker.
     */
    fun onSafPickerUnavailable(error: Throwable) = launch {
        log(tag, WARN) { "SAF picker could not be launched: ${error.asLog()}" }
        safLocations.clearPendingSAFPickerGrant()
        errorEvents.emit(error)
    }

    fun onEmptyTrashConfirmed() = launch {
        log(tag) { "onEmptyTrashConfirmed()" }
        dialogs.dismiss()
        trash.emptyTrash()
    }

    fun onLocationStorageName(name: String?) = safLocations.onLocationStorageName(name)

    fun onRename(result: RenameResult) = launch {
        log(tag) { "onRename($result)" }
        dialogs.dismiss()

        val destination = renameDestination(result) ?: run {
            log(tag, WARN) { "onRename(): ${result.item.path} has no parent to rename within" }
            return@launch
        }
        getWorkspace().execute(
            ExplorerCommand.Move(
                sources = setOf(result.item),
                destination = OperationPathPlan.Destination.RequestedTarget(destination),
                intent = Operation.Metadata.Intent.RENAME,
            )
        )
    }

    /**
     * The sheet opens on the rule this folder owns, if it owns one, so an untouched sheet re-applies
     * exactly what is already in effect and casual re-sorting never creates a rule.
     *
     * Built from the location-matched resolution, so a sheet opened mid-navigation can never show
     * the previous folder's rule; null while this location's rules are still resolving.
     */
    private fun buildSortOptionsState(stateSnap: State): EditSortOptions? {
        val resolution = stateSnap.resolvedSort?.resolution ?: return null
        val overrides = viewSettings.tabOverrides.value
        val ownsRule = resolution.winnerIndex == 0

        return EditSortOptions(
            currentSortSettings = stateSnap.sortSettings,
            isDirectory = stateSnap.currentLocation is ExplorerLocation.Directory,
            scope = when {
                !ownsRule -> SortScope.ALL_FOLDERS
                resolution.ownsFollowDefault -> SortScope.USE_DEFAULT_HERE
                resolution.winnerSubtree -> SortScope.THIS_FOLDER_AND_SUBFOLDERS
                else -> SortScope.THIS_FOLDER
            },
            onlyThisTab = ownsRule && resolution.winnerLayer == SortRuleLayer.TAB,
            // Suppressing needs something to suppress: an ancestor rule, or a marker already here
            canUseDefaultHere = (resolution.winnerIndex ?: 0) > 0 || resolution.ownsFollowDefault,
            inheritedFrom = resolution
                .takeIf { (it.winnerIndex ?: 0) > 0 }
                ?.winnerPath
                ?.userReadablePath,
            suppressedAncestor = resolution
                .takeIf { ownsRule }
                ?.suppressedAncestorPath
                ?.userReadablePath,
            hasTabDefault = overrides.default != null,
            tabRuleCount = overrides.rules.size,
        )
    }

    /**
     * Applies the sheet's choice. Every persistent write clears the same-key tab rule (and, for
     * "All folders", the tab default too): without that the tab layer keeps winning and Apply would
     * be a silent no-op. Nothing here ever deletes an *ancestor* rule - "Use default here" is what
     * suppresses those.
     */
    fun onSortOptions(result: SortOptionsResult) = launch {
        log(tag) { "onSortOptions($result)" }
        dialogs.dismiss()

        val path = (getState().currentLocation as? ExplorerLocation.Directory)?.path
        if (path == null) {
            // Home, Device and Trash have no path to hang a rule on: write the global default and
            // drop the tab default, which would otherwise keep overriding it.
            tabSortStore.update(id) { it.copy(default = null) }
            explorerSettings.sortSettings.value(result.sortSettings)
            return@launch
        }

        val key = path.sortPathKey()
        val serializedPath = json.encodeToString(PolymorphicSerializer(APath::class), path)

        when (result.scope) {
            SortScope.ALL_FOLDERS -> if (result.onlyThisTab) {
                tabSortStore.update(id) { it.copy(default = result.sortSettings, rules = it.rules - key) }
            } else {
                folderSortRules.clear(path)
                tabSortStore.update(id) { it.copy(default = null, rules = it.rules - key) }
                explorerSettings.sortSettings.value(result.sortSettings)
            }

            SortScope.THIS_FOLDER,
            SortScope.THIS_FOLDER_AND_SUBFOLDERS -> {
                val subtree = result.scope == SortScope.THIS_FOLDER_AND_SUBFOLDERS
                if (result.onlyThisTab) {
                    tabSortStore.update(id) {
                        it.copy(
                            rules = it.rules + (
                                key to TabSortRule(
                                    settings = result.sortSettings,
                                    subtree = subtree,
                                    path = serializedPath,
                                )
                                ),
                        )
                    }
                } else {
                    folderSortRules.set(path, result.sortSettings, subtree = subtree)
                    tabSortStore.update(id) { it.copy(rules = it.rules - key) }
                }
            }

            SortScope.USE_DEFAULT_HERE -> if (result.onlyThisTab) {
                tabSortStore.update(id) {
                    it.copy(
                        rules = it.rules + (
                            key to TabSortRule(settings = null, subtree = false, path = serializedPath)
                            ),
                    )
                }
            } else {
                folderSortRules.setFollowsDefault(path)
                tabSortStore.update(id) { it.copy(rules = it.rules - key) }
            }
        }
    }

    fun clearTabSortOverrides() = launch {
        log(tag) { "clearTabSortOverrides()" }
        dialogs.dismiss()
        tabSortStore.clear(id)
    }

    fun onFilterOptions(result: FilterOptionsResult) = launch {
        log(tag) { "onFilterOptions($result)" }
        dialogs.dismiss()
        viewSettings.applyFilterState(
            FilterState(
                includePattern = result.includePattern,
                excludePattern = result.excludePattern,
                fileTypeFilter = result.fileTypeFilter,
            )
        )
    }

    fun onViewStyleApplyToTab(style: ExplorerViewStyle) {
        log(tag) { "onViewStyleApplyToTab($style)" }
        viewSettings.applyToTab(style)
    }

    fun onViewStyleSetAsDefault(style: ExplorerViewStyle) {
        log(tag) { "onViewStyleSetAsDefault($style)" }
        viewSettings.setAsDefault(style)
    }

    fun resetFilters() = launch {
        log(tag) { "resetFilters()" }
        viewSettings.resetFilters()
    }

    fun onShowHiddenItems() = launch {
        log(tag) { "onShowHiddenItems()" }
        viewSettings.applyToTab(viewSettings.viewStyle.value.copy(showHidden = true))
    }

    fun onShowAllItems() = launch {
        log(tag) { "onShowAllItems()" }
        viewSettings.applyToTab(viewSettings.viewStyle.value.copy(showHidden = true))
        viewSettings.resetFilters()
    }

    fun showViewOptions() = launch {
        log(tag) { "showViewOptions()" }
        dialogs.show(ExplorerDialogState.EditViewStyle)
    }

    fun pasteClipboard(clip: ClipboardClip) = launch {
        log(tag) { "pasteClipboard($clip)" }
        dismissDialog()
        // Archive contents are read-only; paste (Ctrl+V / clipboard bar) has no valid target inside an
        // archive, for either a path paste or a text-snippet paste.
        val pasteLocation = getState().currentLocation
        if (pasteLocation is ExplorerLocation.Directory && pasteLocation.path is ArchivePath) return@launch
        if (pasteLocation.hasFixedEntries) return@launch
        when (clip) {
            is ClipboardClip.Paths -> {
                val currentLocation = getState().currentLocation
                if (currentLocation is ExplorerLocation.Directory) {
                    val command = when (clip.mode) {
                        ClipboardClip.Paths.Mode.COPY -> ExplorerCommand.Copy(
                            sources = clip.paths.map { it.lookedUp }.toSet(),
                            destination = OperationPathPlan.Destination.Container(currentLocation.path),
                            intent = Operation.Metadata.Intent.PASTE_COPY,
                        )
                        ClipboardClip.Paths.Mode.CUT -> ExplorerCommand.Move(
                            sources = clip.paths.map { it.lookedUp }.toSet(),
                            destination = OperationPathPlan.Destination.Container(currentLocation.path),
                            intent = Operation.Metadata.Intent.PASTE_MOVE,
                        )
                    }
                    val completed = getWorkspace().execute(command)

                    // Reveal all added items on success (scroll to first, highlight all)
                    if (completed.error == null) {
                        val addedPaths = (completed.report as? Operation.Report.Paths)?.affectedPaths
                            ?.filter { it.change == Operation.Report.Paths.PathChange.Change.ADDED || it.change == Operation.Report.Paths.PathChange.Change.MOVED }
                            ?.map { it.path }
                            ?: emptyList()
                        revealItems(addedPaths)
                    }

                    when (clip.mode) {
                        // Only clear a CUT clip once the move actually succeeded, otherwise the
                        // sources are lost from the clipboard while still on disk.
                        ClipboardClip.Paths.Mode.CUT -> if (completed.error == null) clipboardRepo.remove(clip.id)
                        ClipboardClip.Paths.Mode.COPY -> {
                            if (completed.error == null && clipboardSettings.effectiveRemoveOnPaste(upgradeRepo)) {
                                clipboardRepo.remove(clip.id)
                            }
                        }
                    }
                }
            }

            is ClipboardClip.Text -> {
                // Show filename dialog for text snippet paste
                dialogs.show(CreateFileFromText(clip))
            }
        }
    }

    /**
     * Items dropped on this workspace, ask what to do with them.
     *
     * [destination] is the folder the drop landed on - a row, favorite or breadcrumb; `null` means
     * the content background, where the current listing is the destination.
     */
    fun onDragDropped(payload: WorkspaceDragPayload, destination: APath<*>? = null) = launch {
        log(tag) { "onDragDropped($destination, ${payload.items.size} items from ${payload.sourceWorkspaceId})" }
        if (destination != null) {
            val folder = validateFolderDrop(getState(), payload, destination)
            if (folder == null) {
                log(tag) { "onDragDropped(): Folder drop is not valid, ignoring" }
                return@launch
            }
            if (!checkDropDestination(folder)) return@launch
            dialogs.show(DropConfirmation(payload, folder))
            return@launch
        }
        if (validateTrashDrop(getState(), id, payload)) {
            val paths = payload.items.map { it.path }.toSet()
            if (shouldSkipDeleteConfirmation(paths, permanentRequested = false)) {
                moveDropToTrash(paths)
            } else {
                dialogs.show(TrashDropConfirmation(payload))
            }
            return@launch
        }
        val paneDestination = validateDropDestination(getState(), id, payload)
        if (paneDestination == null) {
            log(tag) { "onDragDropped(): Drop is not valid here, ignoring" }
            return@launch
        }
        dialogs.show(DropConfirmation(payload, paneDestination))
    }

    /**
     * Whether [destination] is a directory this app can write to right now. Only the gateway can
     * answer that for a folder outside the current listing, and a stale answer would let the
     * operation fail after the user already confirmed it.
     */
    private suspend fun checkDropDestination(destination: APath<*>): Boolean {
        val writable = runCatching {
            gatewaySwitch.lookup(destination, LookupOptions()).isDirectory && gatewaySwitch.canWrite(destination)
        }.getOrDefault(false)
        if (!writable) {
            log(tag, WARN) { "checkDropDestination(): Not a writable directory: $destination" }
            errorEvents.emit(WriteException("Drop destination is not writable", destination))
        }
        return writable
    }

    fun onTrashDropConfirmed(payload: WorkspaceDragPayload) {
        log(tag) { "onTrashDropConfirmed(${payload.items.size} items)" }
        // Atomic claim of the dialog: a second invocation (double tap) finds it already gone.
        if (!dialogs.dismissIfCurrent(TrashDropConfirmation(payload))) return
        launch { moveDropToTrash(payload.items.map { it.path }.toSet()) }
    }

    private suspend fun moveDropToTrash(paths: Set<APath<*>>) {
        if (paths.isEmpty()) return
        getWorkspace().execute(
            ExplorerCommand.Delete(
                targets = paths,
                options = ExplorerCommand.Delete.Options(forcePermDelete = false),
            )
        )
        clearSelection()
        // Trash is a virtual location; BrowsingEngine's incremental FS updates key on
        // parent == current.path and don't cover it, so re-list explicitly.
        navigation.refresh()
    }

    fun onDropConfirmed(payload: WorkspaceDragPayload, destination: APath<*>, move: Boolean) = launch {
        log(tag) { "onDropConfirmed(move=$move, ${payload.items.size} items to $destination)" }
        // Atomic claim of the dialog: a second invocation (double tap) finds it already gone and
        // does nothing, so exactly one command is ever launched.
        if (!dialogs.dismissIfCurrent(DropConfirmation(payload, destination))) return@launch

        if (move && !payload.allowMove) {
            log(tag, WARN) { "onDropConfirmed(): Move rejected, the source doesn't allow it" }
            return@launch
        }

        val target = validateFolderDrop(getState(), payload, destination)
        if (target == null) {
            log(tag, WARN) { "onDropConfirmed(): Destination is no longer valid" }
            errorEvents.emit(WriteException("Drop destination is no longer available", destination))
            return@launch
        }
        if (!checkDropDestination(target)) return@launch

        val sources = payload.items.map { it.path }.toSet()
        val command = if (move) {
            ExplorerCommand.Move(
                sources = sources,
                destination = OperationPathPlan.Destination.Container(target),
                intent = Operation.Metadata.Intent.DROP_MOVE,
            )
        } else {
            ExplorerCommand.Copy(
                sources = sources,
                destination = OperationPathPlan.Destination.Container(target),
                intent = Operation.Metadata.Intent.DROP_COPY,
            )
        }

        val completed = getWorkspace().execute(command)
        if (completed.error == null) {
            val addedPaths = (completed.report as? Operation.Report.Paths)?.affectedPaths
                ?.filter { it.change == Operation.Report.Paths.PathChange.Change.ADDED || it.change == Operation.Report.Paths.PathChange.Change.MOVED }
                ?.map { it.path }
                ?: emptyList()
            // Only the listing that shows the destination can reveal them; for a drop onto some
            // other folder the reveal would wait for paths that never enter this listing.
            if ((getState().currentLocation as? ExplorerLocation.Directory)?.path?.matches(target) == true) {
                revealItems(addedPaths)
            }
        }
    }

    fun onCreateFileFromText(clip: ClipboardClip.Text, filename: String) = launch {
        log(tag) { "onCreateFileFromText(filename=$filename)" }
        dismissDialog()

        val currentLocation = getState().currentLocation
        if (currentLocation is ExplorerLocation.Directory) {
            try {
                val filePath = currentLocation.path.child(filename)
                val workspace = getWorkspace()

                // Create and write file
                val command = ExplorerCommand.CreateTextFile(
                    path = filePath,
                    content = clip.content,
                )
                val completed = workspace.execute(command)

                if (completed.error == null) {
                    log(tag, INFO) { "Created text file: $filename with ${clip.content.length} characters" }
                    // Resolving a name conflict by renaming lands the file somewhere other than filePath.
                    val createdPath = (completed.report as? Operation.Report.Paths)?.affectedPaths
                        ?.firstOrNull { it.change == Operation.Report.Paths.PathChange.Change.ADDED }
                        ?.path
                    revealItems(listOfNotNull(createdPath))
                    clipboardRepo.remove(clip.id)
                }
            } catch (e: Exception) {
                log(tag, ERROR) { "Failed to create text file: ${e.asLog()}" }
                errorEvents.emit(e)
            }
        }
    }

    fun removeClipboardEntry(clip: ClipboardClip) {
        log(tag) { "removeClipboardEntry($clip)" }
        dismissDialog()
        chrome.removeClipboardEntry(clip)
    }

    fun clearAllClipboard() = chrome.clearClipboard()

    fun resolveConflict(resolution: PathActionIssue.Resolution) = conflicts.resolve(resolution)

    fun showConflictSheet(operationId: Operation.Id) = conflicts.showSheet(operationId)

    fun dismissConflictSheet() = conflicts.dismissSheet()

    /** What the network gates route to when a free user reaches for a Pro-only network action. */
    private fun navToUpgrade() {
        log(tag, INFO) { "navToUpgrade()" }
        navTo(Nav.Main.upgrade())
    }

    fun navigateToSetup(requirements: PathRequirements) = launch {
        log(tag) { "navigateToSetup(): Opening setup for $requirements" }
        navTo(
            Nav.Main.destSetup(
                typeFilter = requirements.relevantTypes,
                satisfyingCombos = requirements.combos,
                autoCloseWhenComplete = true,
            )
        )
    }

    fun showAddStorageSheet() = safLocations.showAddStorageSheet()

    fun dismissAddStorageSheet() = safLocations.dismissAddStorageSheet()

    fun addSAFLocation() = safLocations.addSAFLocation()

    val storageSuggestions get() = safLocations.storageSuggestions

    fun addSuggestedSAFLocation(suggestion: StorageProviderSuggestion) =
        safLocations.addSuggestedSAFLocation(suggestion)

    suspend fun handleSAFPickerResult(treeUri: Uri) = safLocations.handleSAFPickerResult(treeUri)

    fun launchAndroidDataSAFPicker(grant: SAFPickerGrant) = safLocations.launchAndroidDataSAFPicker(grant)

    suspend fun handleAndroidDataSAFPickerResult(
        treeUri: Uri?,
        grant: SAFPickerGrant
    ) = safLocations.handleAndroidDataSAFPickerResult(treeUri, grant)

    fun shareError(id: Operation.Id) = chrome.shareOperationError(id)

    fun showOperationInHistory(id: Operation.Id) = chrome.showOperationInHistory(id)

    fun confirmErrorShare() = chrome.confirmErrorShare()

    fun dismissErrorShare() = chrome.dismissErrorShare()

    fun cancelOperation(id: Operation.Id) = chrome.cancelOperation(id)

    fun dismissOperation(id: Operation.Id) = chrome.dismissOperation(id)

    fun clearCompletedOperations() = chrome.clearCompletedOperations()

    fun showClipboardInfo(clip: ClipboardClip) {
        log(tag) { "showClipboardInfo($clip)" }
        dialogs.show(ClipboardInfo(clip))
    }

    fun navigateToClipboardSource(clip: ClipboardClip) = launch {
        log(tag) { "navigateToClipboardSource($clip)" }
        dismissDialog()

        when (clip) {
            is ClipboardClip.Paths -> {
                if (clip.paths.isNotEmpty()) {
                    val firstPath = clip.paths.first()
                    val parentPath = firstPath.parent
                    if (parentPath != null) {
                        getWorkspace().navigate(ExplorerNavigation.Target.Directory(parentPath))
                    }
                }
            }
            is ClipboardClip.Text -> {
                val sourcePath = clip.sourcePath
                if (sourcePath != null) {
                    val parentPath = sourcePath.parent
                    if (parentPath != null) {
                        getWorkspace().navigate(ExplorerNavigation.Target.Directory(parentPath))
                    }
                }
            }
        }
    }

    fun copyPathToSystemClipboard(path: String) = launch {
        log(tag) { "copyPathToSystemClipboard($path)" }
        chrome.copyToSystemClipboard(path)
        toastEvents.emit(R.string.explorer_breadcrumb_copy_path_confirmation.toCaString())
    }

    fun setAsDefaultStartLocation(target: ExplorerNavigation.Target) = launch {
        log(tag) { "setAsDefaultStartLocation($target)" }
        val location = when (target) {
            is ExplorerNavigation.Target.Home -> DefaultStartLocation.Home
            is ExplorerNavigation.Target.Device -> DefaultStartLocation.Device
            is ExplorerNavigation.Target.Directory -> DefaultStartLocation.Directory(target.path)
            else -> return@launch // Ignore Trash targets
        }
        explorerSettings.defaultStartLocation.value(location)
        toastEvents.emit(R.string.explorer_breadcrumb_set_as_start_location_confirmation.toCaString())
    }

    fun shareNavigationError() = launch {
        log(tag) { "shareNavigationError()" }
        val error = workspaceReadyState.first()?.error ?: return@launch
        chrome.shareWorkspaceError(errorIncidentStore.getOrFreeze(error))
    }

    fun retryNavigation() = navigation.retryNavigation()

    /** Caches the password, then retries only if the navigation still fails on that same archive. */
    fun onArchiveUnlock(dialog: ExplorerDialogState.ArchiveUnlock, password: String) = launch {
        if (!dialogs.dismissIfCurrent(dialog)) return@launch
        log(tag, INFO) { "onArchiveUnlock(${dialog.container})" }
        unlockAttempts += dialog.container
        archivePasswordStore.set(dialog.container, password.toCharArray())
        val pending = workspaceReadyState.first()?.error?.archivePasswordRequest()
        if (pending?.container == dialog.container) navigation.retryNavigation()
    }

    private fun Throwable.archivePasswordRequest(): ArchivePasswordRequiredException? =
        causeChain.filterIsInstance<ArchivePasswordRequiredException>().firstOrNull()

    /**
     * Pull-to-refresh entry point. Unlike [retryNavigation], which the error card's retry button
     * shares and which has to keep working, a pull is ignored while a selection is active.
     */
    fun onPullToRefresh() {
        if (selection.selectedItems.value.isNotEmpty()) {
            log(tag) { "onPullToRefresh() ignored, selection is active" }
            return
        }
        navigation.retryNavigation()
    }

    fun onPageShown() = awayRefresh.onPageShown()

    fun onPageHidden() = awayRefresh.onPageHidden()

    fun dismissNavigationError() = navigation.dismissNavigationError()

    fun validateFilename(name: String): FilenameValidator.ValidationResult {
        val currentPath = cachedCurrentLocation?.let {
            when (it) {
                is ExplorerLocation.Directory -> it.path
                else -> null
            }
        }
        return if (currentPath != null) {
            filenameValidator.validate(name, currentPath)
        } else {
            FilenameValidator.ValidationResult.Valid
        }
    }

    // Picker mode methods
    fun confirmPickerSelection() = launch {
        log(tag) { "confirmPickerSelection()" }
        val workspace = getWorkspace()
        val config = workspace.pickerConfig ?: run {
            log(tag, WARN) { "confirmPickerSelection() called but not in picker mode" }
            return@launch
        }

        val stateSnap = getState()
        val selectedPaths = pickerHelper.extractSelectedPaths(
            config = config,
            currentLocation = stateSnap.currentLocation,
            selectedItems = stateSnap.selectionState.selectedItems,
        )

        if (selectedPaths.isEmpty()) {
            log(tag, WARN) { "No paths selected" }
            return@launch
        }

        // For SaveAs mode, also validate filename
        val filename: String? = if (config.selection is PickerConfig.Selection.SaveAs) {
            val fn = stateSnap.saveAsFilename.trim()
            if (fn.isBlank()) {
                log(tag, WARN) { "SaveAs mode requires a filename" }
                return@launch
            }
            val validation = validateFilename(fn)
            if (validation is FilenameValidator.ValidationResult.Invalid) {
                throw IllegalArgumentException(
                    "Filename contains invalid characters: ${validation.invalidChars.joinToString("")}",
                )
            }
            fn
        } else {
            null
        }

        log(tag, INFO) { "Picker selection confirmed: ${selectedPaths.size} path(s), filename=$filename" }

        // Emit PickerResult event and close workspace
        workspaceRemote.returnResult(
            WorkspaceEvent.PickerResult(
                workspaceId = id,
                callerWorkspaceId = config.callerWorkspaceId,
                selectedPaths = selectedPaths,
                filename = filename,
            )
        )
    }

    fun cancelPicker() = launch {
        log(tag) { "cancelPicker()" }
        val workspace = getWorkspace()
        val config = workspace.pickerConfig
        if (config == null) {
            log(tag, WARN) { "cancelPicker() called but not in picker mode" }
            return@launch
        }

        log(tag, INFO) { "Picker cancelled" }

        // Emit cancellation event and close workspace
        workspaceRemote.cancelResult(
            workspaceId = id,
            callerWorkspaceId = config.callerWorkspaceId,
        )
    }

    fun updateSaveAsFilename(filename: String) = launch {
        log(tag) { "updateSaveAsFilename($filename)" }
        getWorkspace().updateSaveAsFilename(filename)
    }

    fun goBack() = navigation.goBack()

    fun revealItems(
        paths: List<APath<*>>,
        highlight: Boolean = true,
        destination: String? = null,
        awaitDestinationLoad: Boolean = false,
    ) = navigation.revealItems(
        paths = paths,
        highlight = highlight,
        destination = destination,
        awaitDestinationLoad = awaitDestinationLoad,
    )

    @AssistedFactory
    interface Factory {
        fun create(id: Workspace.Id): ExplorerWorkspaceViewModel
    }

    companion object {
        private const val NAVIGATION_AWAIT_MS = 5_000L
    }
}

/**
 * Pairs an open network info sheet with the row as it is right now.
 *
 * The dialog only remembers which location it was opened for, so a sheet opened while the address
 * was still being looked up shows the answer as soon as the probe reports it. A null item means the
 * location is no longer in the listing, e.g. because it was removed while the sheet was open.
 */
internal fun ExplorerDialogState.withLiveNetworkItem(items: List<ExplorerItem>?): ExplorerDialogState {
    val context = (this as? ItemInfo)?.context as? ItemInfo.InfoContext.SingleNetwork ?: return this
    val item = items
        ?.filterIsInstance<ExplorerItem.Storage.Network>()
        ?.firstOrNull { it.location.id == context.locationId }
    return ItemInfo(context.copy(item = item))
}

/**
 * Everything the chrome says about a listing, derived from the same raw items and settings that
 * produced [items], so a toggle or a navigation can never pair rows with foreign numbers.
 *
 * Top-level for the same reason as [hasSameItemsAs]: unit-testable without VM scaffolding.
 */
internal fun ExplorerViewSettingsController.processListing(
    locationId: String,
    rawItems: List<ExplorerItem>,
    items: List<ExplorerItem>,
    filterState: FilterState,
    useRegexPatterns: Boolean,
    showHidden: Boolean,
    membership: HiddenMembership,
): ExplorerWorkspaceViewModel.ProcessedListing {
    val visibleSize: Long = items.sumOf { item ->
        when {
            item is ExplorerItem.File -> item.lookup.size ?: 0L
            item is ExplorerItem.Trash.Nested && item.isFile -> item.lookup.size ?: 0L
            else -> 0L
        }
    }
    return ExplorerWorkspaceViewModel.ProcessedListing(
        locationId = locationId,
        items = items,
        visibleFileCount = items.count { it is ExplorerItem.File || (it is ExplorerItem.Trash.Nested && it.isFile) },
        visibleDirectoryCount = items.count {
            it is ExplorerItem.Directory || (it is ExplorerItem.Trash.Nested && it.isDirectory)
        },
        // Null rather than zero, the same way the loader reports a folder that totals nothing.
        visibleTotalSize = visibleSize.takeIf { it > 0 },
        // Zero while the tab shows hidden entries, or the chip would offer a sheet whose switch is
        // already on.
        hiddenCount = if (showHidden) 0 else countHiddenEntries(rawItems, membership),
        userHiddenIds = if (membership.keys.isEmpty()) {
            emptySet()
        } else {
            items.filter { membership.isUserHidden(it) }.mapTo(mutableSetOf()) { it.id }
        },
        locationIsEmpty = rawItems.isEmpty(),
        emptyRecovery = emptyRecoveryFor(rawItems, items, filterState, useRegexPatterns, showHidden, membership),
    )
}

/**
 * Null while the hide list has not been read yet, which holds the listing back: publishing without
 * it would flash entries the user hid. Only Recent hides what lies inside a hidden folder, since a
 * folder listing shows a single level.
 *
 * Top-level for the same reason as [hasSameItemsAs]: unit-testable without VM scaffolding.
 */
internal fun hiddenMembershipFor(hiddenPaths: HiddenPaths?, location: ExplorerLocation): HiddenMembership? =
    hiddenPaths?.let { HiddenMembership(keys = it.keys, includeAncestors = location is ExplorerLocation.Recent) }

/**
 * Classified by what each combination actually yields, so the empty state never offers a control
 * that changes nothing on screen. Null means there is nothing to offer: the listing has rows, or
 * the folder is genuinely empty, or the verdict would still be a guess.
 *
 * A [ExplorerItem.Peek] entry is neither a file nor a directory, so both file-type filter branches
 * pass it through. Until the classifier has typed them all, revealing can look like it recovers
 * rows that vanish again a moment later.
 */
private fun ExplorerViewSettingsController.emptyRecoveryFor(
    rawItems: List<ExplorerItem>,
    items: List<ExplorerItem>,
    filterState: FilterState,
    useRegexPatterns: Boolean,
    showHidden: Boolean,
    membership: HiddenMembership,
): EmptyRecovery? {
    if (items.isNotEmpty() || rawItems.isEmpty()) return null
    if (rawItems.any { it is ExplorerItem.Peek }) return null

    val revealing = !showHidden &&
        showsAnythingWhen(rawItems, filterState, useRegexPatterns, showHidden = true, membership = membership)
    val clearing = showsAnythingWhen(rawItems, FilterState(), useRegexPatterns, showHidden, membership)
    return when {
        revealing && clearing -> EmptyRecovery.EITHER
        revealing -> EmptyRecovery.SHOW_HIDDEN
        clearing -> EmptyRecovery.RESET_FILTERS
        else -> EmptyRecovery.SHOW_ALL
    }
}

/**
 * The exact path a rename asks for: [RenameResult.newName] in the folder the renamed item lives in.
 *
 * Derived from the item rather than the listing, so it is correct in Recent too, where the rows are
 * scattered across storage and the location has no path of its own. In a folder listing the two are
 * the same, since a listed item's parent IS the listed folder.
 *
 * Top-level for the same reason as [hasSameItemsAs]: unit-testable without VM scaffolding.
 */
internal fun renameDestination(result: RenameResult): APath<*>? =
    result.item.parent?.child(result.newName)

/**
 * Whether two listings would render the same, i.e. whether the newer one can be dropped.
 *
 * Rows are compared in full. Every variant is a data class, so this drops an exact re-emission and
 * lets everything else through: a phase transition (Peek to Lookup), a renamed or re-probed storage
 * row, and the extended pass that fills in a lookup's child count, ownership and permissions after
 * the first listing was already published.
 *
 * Top-level for the same reason as `applyFavoritePriority`: unit-testable without VM scaffolding.
 */
internal fun List<ExplorerItem>?.hasSameItemsAs(other: List<ExplorerItem>?): Boolean = this == other

/**
 * Whether a delete may act on this location's selection. The rows have to stand for real paths the
 * user owns, which holds for a folder listing and for Recent's index rows alike.
 */
private val ExplorerLocation?.allowsPathDeletion: Boolean
    get() = (this is ExplorerLocation.Directory && !hasFixedEntries) || this is ExplorerLocation.Recent

/** See [ExplorerLocation.Directory.Info.entriesFixed]; the keyboard shortcuts bypass action-bar gating. */
private val ExplorerLocation?.hasFixedEntries: Boolean
    get() = (this as? ExplorerLocation.Directory)?.info?.entriesFixed == true

/**
 * Waits for the tab to actually be SHOWING [location]: a settled [ExplorerWorkspace.State] whose
 * directory has finished loading and has a listing, not the mere request to go there. A location is
 * published as soon as the navigation starts, with no items yet, and highlighting an item that is
 * not in the listing yet does nothing.
 *
 * No deadline: the only thing waiting on it is a highlight that is claimed on arrival, so a load
 * that takes minutes still reveals, and a cancelled wait leaves the hint for the next page.
 *
 * One-shot by construction: it completes on the FIRST arrival, so a later navigation cannot make a
 * reveal fire a second time.
 */
internal suspend fun awaitLoadedLocation(
    states: Flow<ExplorerWorkspace.State>,
    location: APath<*>,
) {
    states
        .filterIsInstance<ExplorerWorkspace.State.Ready>()
        .first { state ->
            val directory = state.currentLocation as? ExplorerLocation.Directory
            directory != null &&
                directory.path.matches(location) &&
                directory.progress == null &&
                directory.items != null
        }
}
