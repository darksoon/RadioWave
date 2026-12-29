// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.favorites

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.ui.theme.RadioAccent

/**
 * Filter row above the favorites grid: "All", one chip per folder, then "New folder".
 * Tapping the already selected folder chip opens its options (rename, move, delete) — the
 * trailing arrow on the selected chip hints at that.
 */
@Composable
internal fun FavoriteFolderChipRow(
    folders: List<FavoriteFolder>,
    selectedFolderId: Long?,
    totalCount: Int,
    countByFolder: Map<Long, Int>,
    onSelectFolder: (Long?) -> Unit,
    onCreateFolder: () -> Unit,
    onRenameFolder: (FavoriteFolder) -> Unit,
    onMoveFolder: (FavoriteFolder, Int) -> Unit,
    onDeleteFolder: (FavoriteFolder) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "folder:all") {
            FolderChip(
                label = stringResource(R.string.favorites_folder_all),
                count = totalCount,
                selected = selectedFolderId == null,
                onClick = { onSelectFolder(null) },
            )
        }
        items(folders, key = { "folder:${it.id}" }) { folder ->
            val selected = folder.id == selectedFolderId
            var showMenu by remember { mutableStateOf(false) }
            Box {
                FolderChip(
                    label = folder.name,
                    count = countByFolder[folder.id] ?: 0,
                    selected = selected,
                    showOptionsHint = selected,
                    onClick = { if (selected) showMenu = true else onSelectFolder(folder.id) },
                )
                val index = folders.indexOf(folder)
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.favorites_folder_rename)) },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onRenameFolder(folder)
                        },
                    )
                    if (index > 0) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.favorites_folder_move_left)) },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null)
                            },
                            onClick = {
                                showMenu = false
                                onMoveFolder(folder, -1)
                            },
                        )
                    }
                    if (index in 0 until folders.lastIndex) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.favorites_folder_move_right)) },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
                            },
                            onClick = {
                                showMenu = false
                                onMoveFolder(folder, 1)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.favorites_folder_delete)) },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                        onClick = {
                            showMenu = false
                            onDeleteFolder(folder)
                        },
                    )
                }
            }
        }
        item(key = "folder:new") {
            FilterChip(
                selected = false,
                onClick = onCreateFolder,
                label = { Text(stringResource(R.string.favorites_folder_new)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = RadioAccent.copy(alpha = 0.14f),
                    labelColor = MaterialTheme.colorScheme.primary,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = false,
                    borderColor = RadioAccent.copy(alpha = 0.35f),
                ),
                shape = RoundedCornerShape(20.dp),
            )
        }
    }
}

@Composable
private fun FolderChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    showOptionsHint: Boolean = false,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = "$label · $count",
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingIcon = if (showOptionsHint) {
            {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = stringResource(R.string.favorites_folder_options),
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            }
        } else {
            null
        },
        // Same chip look as the genre/country filters in Browse.
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = RadioAccent,
            selectedLabelColor = Color.Black,
            selectedTrailingIconColor = Color.Black,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            labelColor = MaterialTheme.colorScheme.onSurface,
        ),
        shape = RoundedCornerShape(20.dp),
    )
}

/**
 * Name dialog for creating ([initialName] empty) or renaming a folder. Blank names and
 * names another folder already uses (ignoring case) keep the confirm button disabled.
 */
@Composable
internal fun FolderNameDialog(
    title: String,
    confirmLabel: String,
    existingNames: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initialName: String = "",
) {
    // Rename starts with the old name selected, so typing replaces it (a plain String
    // value would put the cursor in front of the old name).
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialName, selection = TextRange(0, initialName.length)))
    }
    val name = field.text
    val normalized = FavoriteFolder.normalizeName(name)
    val taken = normalized != null &&
        existingNames.any { FavoriteFolder.nameKey(it) == FavoriteFolder.nameKey(normalized) }
    val canConfirm = normalized != null && !taken

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { value ->
                    val text = FavoriteFolder.truncate(value.text)
                    field = if (text == value.text) value else value.copy(text = text, selection = TextRange(text.length))
                },
                label = { Text(stringResource(R.string.favorites_folder_name_hint)) },
                singleLine = true,
                isError = taken,
                supportingText = if (taken) {
                    { Text(stringResource(R.string.favorites_folder_name_taken)) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (canConfirm) onConfirm(name) }, enabled = canConfirm) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.favorites_add_custom_cancel))
            }
        },
    )
}

@Composable
internal fun DeleteFolderDialog(
    folder: FavoriteFolder,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.favorites_folder_delete_title)) },
        text = { Text(stringResource(R.string.favorites_folder_delete_message, folder.name)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.favorites_folder_delete_yes), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.favorites_confirm_remove_no))
            }
        },
    )
}

/**
 * Picks the folder for one favorite: "No folder", every folder, or "New folder" (which
 * hands over to [onCreateFolder]). Choosing an entry applies it right away.
 */
@Composable
internal fun AssignFolderDialog(
    stationName: String,
    folders: List<FavoriteFolder>,
    currentFolderId: Long?,
    onSelect: (Long?) -> Unit,
    onCreateFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.favorites_folder_assign_title, stationName),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                FolderOptionRow(
                    label = stringResource(R.string.favorites_folder_none),
                    selected = currentFolderId == null,
                    onClick = { onSelect(null) },
                    icon = { Icon(Icons.Outlined.FolderOff, contentDescription = null) },
                )
                folders.forEach { folder ->
                    FolderOptionRow(
                        label = folder.name,
                        selected = folder.id == currentFolderId,
                        onClick = { onSelect(folder.id) },
                        icon = { Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    )
                }
                TextButton(onClick = onCreateFolder, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.favorites_folder_new),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.favorites_add_custom_cancel))
            }
        },
    )
}

@Composable
private fun FolderOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        icon()
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
