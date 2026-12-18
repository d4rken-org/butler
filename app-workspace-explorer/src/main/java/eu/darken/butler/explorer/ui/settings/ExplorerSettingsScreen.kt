package eu.darken.butler.explorer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material.icons.automirrored.twotone.Sort
import androidx.compose.material.icons.twotone.Delete
import androidx.compose.material.icons.twotone.DeleteSweep
import androidx.compose.material.icons.twotone.DeveloperMode
import androidx.compose.material.icons.twotone.FilterList
import androidx.compose.material.icons.twotone.Home
import androidx.compose.material.icons.twotone.QuestionMark
import androidx.compose.material.icons.twotone.Storage
import androidx.compose.material.icons.twotone.TouchApp
import androidx.compose.material.icons.twotone.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import eu.darken.butler.common.error.ErrorEventHandler
import eu.darken.butler.common.navigation.NavigationEventHandler
import eu.darken.butler.common.settings.SettingsCategoryHeader
import eu.darken.butler.common.settings.SettingsDivider
import eu.darken.butler.common.settings.SettingsPreferenceItem
import eu.darken.butler.common.settings.SettingsSwitchItem
import eu.darken.butler.common.ui.DurationInputDialog
import eu.darken.butler.common.ui.SizeInputDialog
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.compose.Preview2
import eu.darken.butler.common.compose.asPathStyle
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.extensions.shownPath
import eu.darken.butler.explorer.R
import eu.darken.butler.explorer.core.DefaultStartLocation
import eu.darken.butler.explorer.core.SortSettings
import kotlin.time.Duration.Companion.days

@Composable
fun ExplorerSettingsScreen(
    state: ExplorerSettingsViewModel.State,
    onNavigateUp: () -> Unit,
    onToggleRegexPatterns: (Boolean) -> Unit,
    onToggleBackButtonNavigation: (Boolean) -> Unit,
    onToggleOpenFilesOnTap: (Boolean) -> Unit,
    onToggleShowSystemLocations: (Boolean) -> Unit,
    onToggleTrash: (Boolean) -> Unit,
    onToggleConfirmTrashMove: (Boolean) -> Unit,
    onAutoDeleteDaysChanged: (Int) -> Unit,
    onMaxSizeChanged: (Long) -> Unit,
    onClearFolderSortRules: () -> Unit,
    onOpenHiddenPaths: () -> Unit,
    onOpenStartLocation: () -> Unit,
    onSelectStartLocation: (DefaultStartLocation) -> Unit,
    onChooseStartFolder: () -> Unit,
    onConfirmStartLocation: () -> Unit,
    onDismissStartLocation: () -> Unit,
) {
    val context = LocalContext.current
    var showEnableTrashDialog by remember { mutableStateOf(false) }
    var showAutoDeleteDialog by remember { mutableStateOf(false) }
    var showMaxSizeDialog by remember { mutableStateOf(false) }
    var showClearFolderSortRulesDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.explorer_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(
                                eu.darken.butler.common.R.string.general_back_action
                            )
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            verticalArrangement = Arrangement.Top
        ) {
            item {
                SettingsCategoryHeader(text = stringResource(R.string.explorer_settings_navigation))
            }

            item {
                SettingsPreferenceItem(
                    icon = Icons.TwoTone.Home,
                    title = stringResource(R.string.explorer_settings_start_location_title),
                    subtitle = stringResource(R.string.explorer_settings_start_location_desc),
                    value = when (val location = state.startLocation) {
                        DefaultStartLocation.Home -> stringResource(R.string.explorer_navigation_home)
                        DefaultStartLocation.Device -> stringResource(R.string.explorer_navigation_device)
                        is DefaultStartLocation.Directory -> location.path.shownPath.get(context)
                    },
                    valueStyle = MaterialTheme.typography.bodyMedium
                        .asPathStyle(textAlign = TextAlign.End)
                        .takeIf { state.startLocation is DefaultStartLocation.Directory },
                    onClick = onOpenStartLocation,
                )
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.AutoMirrored.TwoTone.ArrowBack,
                    title = stringResource(R.string.explorer_settings_back_button_title),
                    subtitle = stringResource(R.string.explorer_settings_back_button_desc),
                    checked = state.useBackButtonForNavigation,
                    onCheckedChange = onToggleBackButtonNavigation,
                )
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.TouchApp,
                    title = stringResource(R.string.explorer_settings_open_on_tap_title),
                    subtitle = stringResource(R.string.explorer_settings_open_on_tap_desc),
                    checked = state.openFilesOnTap,
                    onCheckedChange = onToggleOpenFilesOnTap,
                )
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.DeveloperMode,
                    title = stringResource(R.string.explorer_settings_show_system_locations_title),
                    subtitle = stringResource(R.string.explorer_settings_show_system_locations_desc),
                    checked = state.showSystemLocations,
                    onCheckedChange = onToggleShowSystemLocations,
                )
            }

            item {
                SettingsCategoryHeader(text = stringResource(R.string.explorer_settings_file_display))
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.FilterList,
                    title = stringResource(R.string.explorer_settings_filter_regex_title),
                    subtitle = stringResource(R.string.explorer_settings_filter_regex_desc),
                    checked = state.useRegexPatterns,
                    onCheckedChange = onToggleRegexPatterns,
                )
            }

            item {
                SettingsPreferenceItem(
                    icon = Icons.TwoTone.VisibilityOff,
                    title = stringResource(R.string.explorer_settings_hidden_paths_title),
                    subtitle = stringResource(R.string.explorer_settings_hidden_paths_desc),
                    value = if (state.hiddenPathCount > 0) {
                        pluralStringResource(
                            R.plurals.explorer_settings_hidden_paths_value,
                            state.hiddenPathCount,
                            state.hiddenPathCount,
                        )
                    } else {
                        stringResource(R.string.explorer_settings_hidden_paths_value_none)
                    },
                    onClick = onOpenHiddenPaths,
                    showValueArrow = false,
                )
            }

            if (state.folderSortRuleCount > 0) {
                item {
                    SettingsPreferenceItem(
                        icon = Icons.AutoMirrored.TwoTone.Sort,
                        title = stringResource(R.string.explorer_settings_folder_sort_rules_title),
                        subtitle = stringResource(R.string.explorer_settings_folder_sort_rules_desc),
                        value = pluralStringResource(
                            R.plurals.explorer_settings_folder_sort_rules_value,
                            state.folderSortRuleCount,
                            state.folderSortRuleCount,
                        ),
                        onClick = { showClearFolderSortRulesDialog = true },
                        showValueArrow = false,
                    )
                }
            }

            item {
                SettingsCategoryHeader(text = stringResource(R.string.explorer_settings_trash_category))
            }

            item {
                SettingsSwitchItem(
                    icon = Icons.TwoTone.Delete,
                    title = stringResource(R.string.explorer_settings_trash_enabled_title),
                    subtitle = stringResource(R.string.explorer_settings_trash_enabled_desc),
                    checked = state.trashEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            showEnableTrashDialog = true
                        } else {
                            onToggleTrash(false)
                        }
                    },
                )
            }

            if (state.trashEnabled) {
                item {
                    SettingsSwitchItem(
                        icon = Icons.TwoTone.QuestionMark,
                        title = stringResource(R.string.explorer_settings_trash_confirm_title),
                        subtitle = stringResource(R.string.explorer_settings_trash_confirm_desc),
                        checked = state.confirmTrashMove,
                        onCheckedChange = onToggleConfirmTrashMove,
                    )
                    SettingsDivider()
                }

                item {
                    SettingsPreferenceItem(
                        icon = Icons.TwoTone.DeleteSweep,
                        title = stringResource(R.string.explorer_settings_trash_auto_delete_title),
                        subtitle = stringResource(R.string.explorer_settings_trash_auto_delete_summary),
                        value = stringResource(
                            R.string.explorer_settings_trash_auto_delete_value,
                            state.trashAutoDeleteDays
                        ),
                        onClick = { showAutoDeleteDialog = true },
                    )
                    SettingsDivider()
                }

                item {
                    SettingsPreferenceItem(
                        icon = Icons.TwoTone.Storage,
                        title = stringResource(R.string.explorer_settings_trash_max_size_title),
                        subtitle = stringResource(R.string.explorer_settings_trash_max_size_summary),
                        value = stringResource(
                            R.string.explorer_settings_trash_max_size_value,
                            state.trashMaxSizeMB
                        ),
                        onClick = { showMaxSizeDialog = true },
                    )
                }
            }
        }
    }

    state.startLocationDialog?.takeIf { !it.picking }?.let { dialog ->
        StartLocationDialog(
            dialog = dialog,
            onSelect = onSelectStartLocation,
            onChooseFolder = onChooseStartFolder,
            onConfirm = onConfirmStartLocation,
            onDismiss = onDismissStartLocation,
        )
    }

    if (showClearFolderSortRulesDialog) {
        AlertDialog(
            onDismissRequest = { showClearFolderSortRulesDialog = false },
            title = {
                Text(text = stringResource(R.string.explorer_settings_folder_sort_rules_clear_confirm_title))
            },
            text = {
                Text(text = stringResource(R.string.explorer_settings_folder_sort_rules_clear_confirm_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearFolderSortRules()
                        showClearFolderSortRulesDialog = false
                    }
                ) {
                    Text(text = stringResource(R.string.explorer_settings_folder_sort_rules_clear_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearFolderSortRulesDialog = false }) {
                    Text(text = stringResource(eu.darken.butler.common.R.string.general_cancel_action))
                }
            }
        )
    }

    if (showEnableTrashDialog) {
        AlertDialog(
            onDismissRequest = { showEnableTrashDialog = false },
            title = {
                Text(text = stringResource(R.string.explorer_settings_trash_enable_dialog_title))
            },
            text = {
                Text(text = stringResource(R.string.explorer_settings_trash_enable_dialog_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onToggleTrash(true)
                        showEnableTrashDialog = false
                    }
                ) {
                    Text(text = stringResource(R.string.explorer_settings_trash_enable_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showEnableTrashDialog = false }
                ) {
                    Text(text = stringResource(eu.darken.butler.common.R.string.general_cancel_action))
                }
            }
        )
    }

    if (showAutoDeleteDialog) {
        DurationInputDialog(
            title = stringResource(R.string.explorer_settings_trash_auto_delete_dialog_title),
            currentDuration = state.trashAutoDeleteDays.days,
            minimumDuration = 1.days,
            maximumDuration = 365.days,
            defaultDuration = 30.days,
            onDismiss = { showAutoDeleteDialog = false },
            onConfirm = { duration ->
                onAutoDeleteDaysChanged(duration.inWholeDays.toInt())
                showAutoDeleteDialog = false
            },
        )
    }

    if (showMaxSizeDialog) {
        SizeInputDialog(
            title = stringResource(R.string.explorer_settings_trash_max_size_dialog_title),
            currentSize = state.trashMaxSizeMB * 1024L * 1024L,
            minimumSize = 1L * 1024L * 1024L,
            maximumSize = 10L * 1024L * 1024L * 1024L,
            defaultSize = 500L * 1024L * 1024L,
            onDismiss = { showMaxSizeDialog = false },
            onConfirm = { bytes ->
                onMaxSizeChanged(bytes / (1024L * 1024L))
                showMaxSizeDialog = false
            },
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ExplorerSettingsScreenPreview() {
    ExplorerSettingsScreen(
        state = ExplorerSettingsViewModel.State(
            sortSettings = SortSettings(),
            useRegexPatterns = false,
            useBackButtonForNavigation = true,
            startLocation = DefaultStartLocation.Directory(LocalPath.build("/storage/emulated/0/Download")),
            hiddenPathCount = 3,
        ),
        onNavigateUp = {},
        onToggleRegexPatterns = {},
        onToggleBackButtonNavigation = {},
        onToggleOpenFilesOnTap = {},
        onToggleShowSystemLocations = {},
        onToggleTrash = {},
        onToggleConfirmTrashMove = {},
        onAutoDeleteDaysChanged = {},
        onMaxSizeChanged = {},
        onClearFolderSortRules = {},
        onOpenHiddenPaths = {},
        onOpenStartLocation = {},
        onSelectStartLocation = {},
        onChooseStartFolder = {},
        onConfirmStartLocation = {},
        onDismissStartLocation = {},
    )
}

@Composable
fun ExplorerSettingsScreenHost(vm: ExplorerSettingsViewModel = hiltViewModel()) {
    ErrorEventHandler(vm)
    NavigationEventHandler(vm)

    val state by vm.state.collectAsState(initial = null)

    state?.let { vmState ->
        ExplorerSettingsScreen(
            state = vmState,
            onNavigateUp = { vm.navUp() },
            onToggleRegexPatterns = { vm.toggleRegexPatterns(it) },
            onToggleBackButtonNavigation = { vm.toggleBackButtonNavigation(it) },
            onToggleOpenFilesOnTap = { vm.toggleOpenFilesOnTap(it) },
            onToggleShowSystemLocations = { vm.toggleShowSystemLocations(it) },
            onToggleTrash = { vm.toggleTrash(it) },
            onToggleConfirmTrashMove = { vm.toggleConfirmTrashMove(it) },
            onAutoDeleteDaysChanged = { vm.setTrashAutoDeleteDays(it) },
            onMaxSizeChanged = { vm.setTrashMaxSizeMB(it) },
            onClearFolderSortRules = { vm.clearFolderSortRules() },
            onOpenHiddenPaths = { vm.openHiddenPaths() },
            onOpenStartLocation = { vm.openStartLocationDialog() },
            onSelectStartLocation = { vm.selectStartLocation(it) },
            onChooseStartFolder = { vm.chooseStartFolder() },
            onConfirmStartLocation = { vm.confirmStartLocation() },
            onDismissStartLocation = { vm.dismissStartLocationDialog() },
        )
    }
}