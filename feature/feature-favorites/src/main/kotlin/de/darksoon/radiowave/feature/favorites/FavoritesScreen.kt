// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.favorites

import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import de.darksoon.radiowave.core.ui.R as CoreUiR
import de.darksoon.radiowave.core.ui.shortcut.rememberAddToHomeScreen
import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells.Adaptive
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.NotificationAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.ui.components.ErrorState
import de.darksoon.radiowave.core.ui.components.FavoritesSkeletonLoader
import de.darksoon.radiowave.core.ui.components.LoadingState
import de.darksoon.radiowave.core.ui.components.RadioWaveScreenHeader
import de.darksoon.radiowave.core.ui.components.StationLogoImage
import de.darksoon.radiowave.core.ui.components.StationNameText
import de.darksoon.radiowave.core.ui.components.StreamQualityBadge
import de.darksoon.radiowave.core.ui.components.rememberCountryName
import de.darksoon.radiowave.core.ui.theme.RadioAccent
import de.darksoon.radiowave.feature.favorites.R
import de.darksoon.radiowave.feature.reminders.ReminderEditorDialog
import de.darksoon.radiowave.feature.reminders.R as RemindersR

@Composable
fun FavoritesScreen(
    modifier: Modifier = Modifier,
    viewModel: FavoritesViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val confirmRemove by viewModel.confirmRemove.collectAsStateWithLifecycle()
    var pendingUnfavoriteUuid by remember { mutableStateOf<String?>(null) }
    var pendingDeleteCustomUuid by remember { mutableStateOf<String?>(null) }
    var showAddCustomDialog by remember { mutableStateOf(false) }
    // Folder dialogs. Keyed by id/uuid, not by object, so a list update while a dialog is
    // open can't leave it pointing at a stale copy.
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var renameFolderId by remember { mutableStateOf<Long?>(null) }
    var deleteFolderId by remember { mutableStateOf<Long?>(null) }
    var assignFolderUuid by remember { mutableStateOf<String?>(null) }
    var remindStationUuid by rememberSaveable { mutableStateOf<String?>(null) }
    // Set when "New folder" is chosen inside the assign dialog: the new folder then gets
    // this station instead of becoming the selected filter.
    var createFolderForUuid by remember { mutableStateOf<String?>(null) }
    // Landscape is where car head units live: bigger targets, and removing a favorite always
    // asks first — a mis-tap while driving would otherwise drop it silently.
    val carLayout = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    when {
        uiState.isLoading -> FavoritesSkeletonLoader(modifier = modifier)
        uiState.hasError -> ErrorState(
            message = stringResource(R.string.favorites_error_load),
            onRetry = { viewModel.retry() },
            modifier = modifier,
        )
        uiState.stations.isEmpty() && uiState.customStations.isEmpty() -> EmptyFavorites(
            onAddCustom = { showAddCustomDialog = true },
            modifier = modifier,
        )
        else -> FavoritesContent(
            stations = uiState.visibleStations,
            customStations = if (uiState.selectedFolder == null) uiState.customStations else emptyList(),
            folders = uiState.folders,
            selectedFolder = uiState.selectedFolder,
            totalFavoriteCount = uiState.stations.size,
            countByFolder = uiState.folderAssignments.values.groupingBy { it }.eachCount(),
            onSelectFolder = viewModel::selectFolder,
            onCreateFolder = {
                createFolderForUuid = null
                showCreateFolderDialog = true
            },
            onRenameFolder = { folder -> renameFolderId = folder.id },
            onMoveFolder = viewModel::moveFolder,
            onDeleteFolder = { folder -> deleteFolderId = folder.id },
            onAssignFolder = { station -> assignFolderUuid = station.uuid },
            onRemind = { station -> remindStationUuid = station.uuid },
            playingUuid = playerState.currentStation?.uuid,
            isAudioPlaying = playerState.isPlaying,
            onPlayClick = viewModel::playStation,
            onPauseClick = viewModel::pause,
            onToggleFavorite = { station ->
                if (confirmRemove || carLayout) {
                    pendingUnfavoriteUuid = station.uuid
                } else {
                    // Without a question first: at least a way back.
                    viewModel.removeFavorite(station)
                }
            },
            onMoveFavoriteUp = viewModel::moveFavoriteUp,
            onMoveFavoriteToTop = viewModel::moveFavoriteToTop,
            onDeleteCustomStation = { station -> pendingDeleteCustomUuid = station.uuid },
            onAddCustomStation = { showAddCustomDialog = true },
            carLayout = carLayout,
            modifier = modifier,
        )
    }

    val removed by viewModel.removedFavorite.collectAsStateWithLifecycle()
    UndoRemoveSnackbar(
        removed = removed,
        onUndo = viewModel::undoRemove,
        onDone = viewModel::forgetRemoved,
    )

    val stationToUnfavorite = uiState.stations.firstOrNull { it.uuid == pendingUnfavoriteUuid }
    if (stationToUnfavorite != null) {
        AlertDialog(
            onDismissRequest = { pendingUnfavoriteUuid = null },
            title = { Text(stringResource(R.string.favorites_confirm_remove_title)) },
            text = {
                Text(stringResource(R.string.favorites_confirm_remove_message, stationToUnfavorite.name))
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.toggleFavorite(stationToUnfavorite)
                    pendingUnfavoriteUuid = null
                }) {
                    Text(stringResource(R.string.favorites_confirm_remove_yes), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnfavoriteUuid = null }) {
                    Text(stringResource(R.string.favorites_confirm_remove_no))
                }
            },
        )
    }

    val stationToDelete = uiState.customStations.firstOrNull { it.uuid == pendingDeleteCustomUuid }
    if (stationToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteCustomUuid = null },
            title = { Text(stringResource(R.string.favorites_confirm_delete_custom_title)) },
            text = {
                Text(stringResource(R.string.favorites_confirm_delete_custom_message, stationToDelete.name))
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteCustomStation(stationToDelete)
                    pendingDeleteCustomUuid = null
                }) {
                    Text(stringResource(R.string.favorites_confirm_delete_custom_yes), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteCustomUuid = null }) {
                    Text(stringResource(R.string.favorites_add_custom_cancel))
                }
            },
        )
    }

    uiState.stations.firstOrNull { it.uuid == remindStationUuid }?.let { station ->
        ReminderEditorDialog(station = station, onDismiss = { remindStationUuid = null })
    }

    if (showAddCustomDialog) {
        AddCustomStationDialog(
            onConfirm = { name, url ->
                viewModel.addCustomStation(name, url)
                showAddCustomDialog = false
            },
            onDismiss = { showAddCustomDialog = false },
        )
    }

    FolderDialogs(
        uiState = uiState,
        showCreateFolderDialog = showCreateFolderDialog,
        renameFolderId = renameFolderId,
        deleteFolderId = deleteFolderId,
        assignFolderUuid = assignFolderUuid,
        onCreateFolder = { name ->
            val station = uiState.stations.firstOrNull { it.uuid == createFolderForUuid }
            viewModel.createFolder(name, assignStation = station)
            showCreateFolderDialog = false
            createFolderForUuid = null
        },
        onDismissCreate = {
            showCreateFolderDialog = false
            createFolderForUuid = null
        },
        onRename = { folder, name ->
            viewModel.renameFolder(folder, name)
            renameFolderId = null
        },
        onDismissRename = { renameFolderId = null },
        onDelete = { folder ->
            viewModel.deleteFolder(folder)
            deleteFolderId = null
        },
        onDismissDelete = { deleteFolderId = null },
        onAssign = { station, folderId ->
            viewModel.setFavoriteFolder(station, folderId)
            assignFolderUuid = null
        },
        onCreateFolderFromAssign = { station ->
            assignFolderUuid = null
            createFolderForUuid = station.uuid
            showCreateFolderDialog = true
        },
        onDismissAssign = { assignFolderUuid = null },
    )
}

/** "… removed from favorites – Undo", above the mini player. */
@Composable
private fun UndoRemoveSnackbar(removed: RemovedFavorite?, onUndo: (RemovedFavorite) -> Unit, onDone: (RemovedFavorite) -> Unit) {
    val hostState = remember { SnackbarHostState() }
    val message = removed?.let { stringResource(R.string.favorites_removed, it.station.name) }
    val undoLabel = stringResource(R.string.favorites_undo)
    LaunchedEffect(removed) {
        if (removed == null || message == null) return@LaunchedEffect
        val result = hostState.showSnackbar(message, actionLabel = undoLabel, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) onUndo(removed) else onDone(removed)
    }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        SnackbarHost(hostState = hostState, modifier = Modifier.padding(bottom = 104.dp))
    }
}

@Composable
private fun FolderDialogs(
    uiState: FavoritesUiState,
    showCreateFolderDialog: Boolean,
    renameFolderId: Long?,
    deleteFolderId: Long?,
    assignFolderUuid: String?,
    onCreateFolder: (String) -> Unit,
    onDismissCreate: () -> Unit,
    onRename: (FavoriteFolder, String) -> Unit,
    onDismissRename: () -> Unit,
    onDelete: (FavoriteFolder) -> Unit,
    onDismissDelete: () -> Unit,
    onAssign: (Station, Long?) -> Unit,
    onCreateFolderFromAssign: (Station) -> Unit,
    onDismissAssign: () -> Unit,
) {
    val folderNames = uiState.folders.map { it.name }

    if (showCreateFolderDialog) {
        FolderNameDialog(
            title = stringResource(R.string.favorites_folder_new),
            confirmLabel = stringResource(R.string.favorites_folder_create),
            existingNames = folderNames,
            onConfirm = onCreateFolder,
            onDismiss = onDismissCreate,
        )
    }

    uiState.folders.firstOrNull { it.id == renameFolderId }?.let { folder ->
        FolderNameDialog(
            title = stringResource(R.string.favorites_folder_rename_dialog_title),
            confirmLabel = stringResource(R.string.favorites_folder_save),
            existingNames = uiState.folders.filter { it.id != folder.id }.map { it.name },
            initialName = folder.name,
            onConfirm = { name -> onRename(folder, name) },
            onDismiss = onDismissRename,
        )
    }

    uiState.folders.firstOrNull { it.id == deleteFolderId }?.let { folder ->
        DeleteFolderDialog(
            folder = folder,
            onConfirm = { onDelete(folder) },
            onDismiss = onDismissDelete,
        )
    }

    uiState.stations.firstOrNull { it.uuid == assignFolderUuid }?.let { station ->
        AssignFolderDialog(
            stationName = station.name,
            folders = uiState.folders,
            currentFolderId = uiState.folderOf(station)?.id,
            onSelect = { folderId -> onAssign(station, folderId) },
            onCreateFolder = { onCreateFolderFromAssign(station) },
            onDismiss = onDismissAssign,
        )
    }
}

@Composable
private fun FavoritesContent(
    stations: List<Station>,
    customStations: List<Station>,
    folders: List<FavoriteFolder>,
    selectedFolder: FavoriteFolder?,
    totalFavoriteCount: Int,
    countByFolder: Map<Long, Int>,
    onSelectFolder: (Long?) -> Unit,
    onCreateFolder: () -> Unit,
    onRenameFolder: (FavoriteFolder) -> Unit,
    onMoveFolder: (FavoriteFolder, Int) -> Unit,
    onDeleteFolder: (FavoriteFolder) -> Unit,
    onAssignFolder: (Station) -> Unit,
    onRemind: (Station) -> Unit,
    playingUuid: String?,
    isAudioPlaying: Boolean,
    onPlayClick: (Station) -> Unit,
    onPauseClick: () -> Unit,
    onToggleFavorite: (Station) -> Unit,
    onMoveFavoriteUp: (Station) -> Unit,
    onMoveFavoriteToTop: (Station) -> Unit,
    onDeleteCustomStation: (Station) -> Unit,
    onAddCustomStation: () -> Unit,
    carLayout: Boolean = false,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        // Fewer, larger cards in landscape so each target is easy to hit while driving.
        columns = Adaptive(minSize = if (carLayout) 210.dp else 148.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Titel jetzt über den Marken-Header aus core-ui
                // (Header-Art + Wortmarke + Titel) statt headlineLarge-Text in Weiß.
                RadioWaveScreenHeader(
                    title = stringResource(R.string.favorites_screen_title),
                    modifier = Modifier.weight(1f),
                )
                if (stations.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = RadioAccent.copy(alpha = 0.14f),
                    ) {
                        Text(
                            text = stations.size.toString(),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            // Textfarbe colorScheme.primary statt RadioAccent.
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }

        if (totalFavoriteCount > 0 || folders.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "folder-chips") {
                FavoriteFolderChipRow(
                    folders = folders,
                    selectedFolderId = selectedFolder?.id,
                    totalCount = totalFavoriteCount,
                    countByFolder = countByFolder,
                    onSelectFolder = onSelectFolder,
                    onCreateFolder = onCreateFolder,
                    onRenameFolder = onRenameFolder,
                    onMoveFolder = onMoveFolder,
                    onDeleteFolder = onDeleteFolder,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }

        if (selectedFolder != null && stations.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "folder-empty") {
                EmptyFolderHint()
            }
        }

        // Item-Key mit Präfix, damit Favorit und eigener Sender mit
        // gleicher UUID nicht kollidieren.
        items(stations, key = { "favorite:${it.uuid}" }) { station ->
            val isActive = station.uuid == playingUuid
            FavoriteStationCard(
                large = carLayout,
                station = station,
                isActive = isActive,
                isAudioPlaying = isAudioPlaying,
                onPlayClick = { onPlayClick(station) },
                onPauseClick = onPauseClick,
                onToggleFavorite = { onToggleFavorite(station) },
                onMoveUpClick = { onMoveFavoriteUp(station) },
                onMoveToTopClick = { onMoveFavoriteToTop(station) },
                onAssignFolderClick = { onAssignFolder(station) },
                onRemindClick = { onRemind(station) },
            )
        }

        // "My Stations" section — only under "All"; a folder view shows just its favorites.
        if (selectedFolder == null) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (stations.isNotEmpty()) 8.dp else 0.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.favorites_custom_section_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Surface(
                    onClick = onAddCustomStation,
                    shape = RoundedCornerShape(10.dp),
                    color = RadioAccent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, RadioAccent.copy(alpha = 0.35f)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.favorites_add_custom_station),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }

        items(customStations, key = { "custom:${it.uuid}" }) { station ->
            val isActive = station.uuid == playingUuid
            FavoriteStationCard(
                large = carLayout,
                station = station,
                isActive = isActive,
                isAudioPlaying = isAudioPlaying,
                isCustom = true,
                onPlayClick = { onPlayClick(station) },
                onPauseClick = onPauseClick,
                onToggleFavorite = { onDeleteCustomStation(station) },
                onMoveUpClick = {},
                onMoveToTopClick = {},
            )
        }
    }
}

@Composable
private fun AddCustomStationDialog(
    onConfirm: (name: String, url: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val urlValid = remember(url) {
        // don't show error until user types something
        url.isBlank() || StationInputValidator.isValidStreamUrl(url)
    }
    val blocked = remember(name, url) {
        name.isNotBlank() && url.isNotBlank() && urlValid &&
            StationInputValidator.validate(Station(uuid = "preview", name = name, streamUrl = url)) ==
            StationInputValidator.Result.Blocked
    }
    val canConfirm = name.isNotBlank() && url.isNotBlank() && urlValid && !blocked

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.favorites_add_custom_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(StationInputValidator.MAX_NAME_LENGTH) },
                    label = { Text(stringResource(R.string.favorites_add_custom_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.take(StationInputValidator.MAX_URL_LENGTH) },
                    label = { Text(stringResource(R.string.favorites_add_custom_url_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = !urlValid || blocked,
                    supportingText = when {
                        !urlValid -> {
                            { Text(stringResource(R.string.favorites_add_custom_url_invalid)) }
                        }
                        blocked -> {
                            { Text(stringResource(R.string.favorites_add_custom_blocked)) }
                        }
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (canConfirm) onConfirm(name, url) }, enabled = canConfirm) {
                Text(stringResource(R.string.favorites_add_custom_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.favorites_add_custom_cancel))
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteStationCard(
    station: Station,
    isActive: Boolean,
    isAudioPlaying: Boolean,
    onPlayClick: () -> Unit,
    onPauseClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoveUpClick: () -> Unit,
    onMoveToTopClick: () -> Unit,
    onAssignFolderClick: (() -> Unit)? = null,
    onRemindClick: (() -> Unit)? = null,
    isCustom: Boolean = false,
    large: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val cardHeight = if (large) 252.dp else 196.dp
    val logoSize = if (large) 84.dp else 64.dp
    val reorderButtonSize = if (large) 40.dp else 26.dp
    val playButtonSize = if (large) 52.dp else 34.dp
    val heartButtonSize = if (large) 44.dp else 30.dp
    val actionSpacing = if (large) 12.dp else 6.dp
    // „Nach oben“/„Ganz nach oben“ stecken jetzt in einem
    // „Mehr Aktionen“-Menü statt in zwei eigenen Kreisknöpfen.
    var showActions by remember { mutableStateOf(false) }
    val addToHomeScreen = rememberAddToHomeScreen()
    Card(
        // Fixed height so all cards in the grid line up cleanly. Content inside
        // (logo + name + subtitle + actions) is sized to fit comfortably at 196dp;
        // longer names get ellipsised, tags are limited to one row.
        modifier = modifier
            .fillMaxWidth()
            .height(cardHeight)
            .clip(RoundedCornerShape(16.dp))
            // Long-press files the favorite into a folder (same as ⋮ → "Move to folder").
            .combinedClickable(
                role = Role.Button,
                onClick = onPlayClick,
                onLongClick = onAssignFolderClick,
                onLongClickLabel = if (onAssignFolderClick != null) {
                    stringResource(R.string.favorites_folder_assign)
                } else {
                    null
                },
            ),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        border = if (isActive)
            BorderStroke(1.5.dp, RadioAccent.copy(alpha = 0.65f))
        else
            // outline α0.5 statt White α0.14 (Hell-Theme-tauglich).
            BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            // Verlauf aus surfaceVariant statt Weiß-Transparenzen.
                            colors = if (isActive) listOf(
                                RadioAccent.copy(alpha = 0.12f),
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            ) else listOf(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                            ),
                        ),
                    )
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    StationLogo(
                        imageUrl = station.faviconUrl,
                        homepageUrl = station.homepageUrl,
                        stationName = station.name,
                        isActive = isActive,
                        modifier = Modifier.size(logoSize),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    StationNameText(
                        name = station.name,
                        style = (if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge)
                            .copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                    )
                    val subtitle = listOfNotNull(
                        rememberCountryName(station.countryCode, station.country),
                        station.language?.takeIf { it.isNotBlank() },
                    ).joinToString(separator = " • ")
                    Text(
                        text = subtitle.ifBlank { " " },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = if (subtitle.isBlank()) 0f else 1f,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    StreamQualityBadge(
                        codec = station.codec,
                        bitrate = station.bitrate,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(actionSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isCustom) {
                        Box {
                            Surface(
                                onClick = { showActions = true },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                                modifier = Modifier.size(reorderButtonSize).minimumInteractiveComponentSize(),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(R.string.favorites_more_actions),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxSize().padding(3.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showActions,
                                onDismissRequest = { showActions = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.favorites_move_to_top)) },
                                    onClick = {
                                        showActions = false
                                        onMoveToTopClick()
                                    },
                                    leadingIcon = { Icon(Icons.Filled.VerticalAlignTop, contentDescription = null) },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.favorites_move_up)) },
                                    onClick = {
                                        showActions = false
                                        onMoveUpClick()
                                    },
                                    leadingIcon = { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null) },
                                )
                                if (onAssignFolderClick != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.favorites_folder_assign)) },
                                        onClick = {
                                            showActions = false
                                            onAssignFolderClick()
                                        },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null) },
                                    )
                                }
                                if (onRemindClick != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(RemindersR.string.reminders_add)) },
                                        onClick = {
                                            showActions = false
                                            onRemindClick()
                                        },
                                        leadingIcon = { Icon(Icons.Outlined.NotificationAdd, contentDescription = null) },
                                    )
                                }
                                if (addToHomeScreen != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(CoreUiR.string.core_ui_add_to_home_screen)) },
                                        onClick = {
                                            showActions = false
                                            addToHomeScreen(station)
                                        },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.AddToHomeScreen, contentDescription = null) },
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        onClick = if (isActive && isAudioPlaying) onPauseClick else onPlayClick,
                        shape = CircleShape,
                        color = if (isActive) RadioAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (isActive) 1.5.dp else 1.dp,
                            color = if (isActive) RadioAccent.copy(alpha = 0.65f)
                            else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.size(playButtonSize).minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = if (isActive && isAudioPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (isActive && isAudioPlaying) R.string.favorites_cd_pause
                                else R.string.favorites_cd_play,
                            ),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxSize().padding(7.dp),
                        )
                    }

                    Surface(
                        onClick = onToggleFavorite,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                        modifier = Modifier.size(heartButtonSize).minimumInteractiveComponentSize(),
                    ) {
                        Icon(
                            imageVector = if (isCustom) Icons.Filled.Delete else Icons.Filled.Favorite,
                            contentDescription = if (isCustom)
                                stringResource(R.string.favorites_cd_delete, station.name)
                            else
                                stringResource(R.string.favorites_cd_remove, station.name),
                            // Tint colorScheme.primary statt 0xFFFF5A7A.
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                        )
                    }
                }
            }

            if (isActive) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    shape = RoundedCornerShape(6.dp),
                    // primary α0.88 statt RadioAccent α0.88.
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f),
                ) {
                    Text(
                        text = "▶",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StationLogo(
    imageUrl: String?,
    homepageUrl: String? = null,
    stationName: String,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (isActive) Modifier.border(2.dp, RadioAccent.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                else Modifier,
            )
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl.isNullOrBlank() && homepageUrl.isNullOrBlank()) {
            LogoFallback(stationName = stationName)
        } else {
            StationLogoImage(
                imageUrl = imageUrl,
                homepageUrl = homepageUrl,
                contentDescription = stationName,
                modifier = Modifier.fillMaxSize(),
                loading = { LogoFallback(stationName = stationName) },
                error = { LogoFallback(stationName = stationName) },
            )
        }
    }
}

@Composable
private fun LogoFallback(stationName: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stationName.firstOrNull()?.uppercase() ?: "?",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun EmptyFavorites(onAddCustom: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize().padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // Icon mit Glow-Effekt
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                RadioAccent.copy(alpha = 0.22f),
                                Color.Transparent,
                            ),
                        ),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .background(RadioAccent.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.favorites_empty_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.favorites_empty_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(24.dp))
            Surface(
                onClick = onAddCustom,
                shape = RoundedCornerShape(14.dp),
                color = RadioAccent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, RadioAccent.copy(alpha = 0.40f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.favorites_cd_add),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.favorites_add_custom_station),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyFolderHint(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(RadioAccent.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.FolderOpen,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.favorites_folder_empty_title),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.favorites_folder_empty_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
