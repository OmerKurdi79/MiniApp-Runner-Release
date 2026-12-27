package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.MiniAppItem
import com.example.storage.MiniAppStorageManager
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftSurfaceSolid
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MatteCrimson
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageInk
import com.example.ui.theme.StealthBlue
import com.example.util.rememberIsAndroidTv
import com.example.util.rememberTvTextEditState
import com.example.util.tvDpadEscape
import com.example.util.tvKeyboardGate
import com.example.ui.theme.StealthBlueTint
import java.io.File

/**
 * Source-level MiniApp Rename Dialog:
 * Updates HTML <title> (plus manifest.json / widget.json if present) AND renames
 * the source folder or .html file on disk while migrating isolated saved data.
 */
@Composable
fun RenameMiniAppDialog(
    item: MiniAppItem,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirmRename: (newTitle: String, newSourceName: String?) -> Unit
) {
    val currentDiskName = remember(item.appRootPath) { File(item.appRootPath).name }
    var titleInput by remember(item.id) { mutableStateOf(item.title) }
    var alsoRenameDisk by remember(item.id) { mutableStateOf(true) }
    var sourceNameInput by remember(item.id) { mutableStateOf(currentDiskName) }
    var userEditedSourceName by remember(item.id) { mutableStateOf(false) }

    val illegalPattern = remember { Regex("[/\\\\:*?\"<>|\\u0000\\r\\n]") }
    val trimmedTitle = titleInput.trim()
    val trimmedSource = sourceNameInput.trim()

    val validationError = when {
        trimmedTitle.isBlank() -> "App name cannot be empty"
        alsoRenameDisk && trimmedSource.isBlank() -> "Source ${if (item.isFolderApp) "folder" else "file"} name cannot be empty"
        alsoRenameDisk && (trimmedSource.startsWith(".") || trimmedSource.contains("..") || illegalPattern.containsMatchIn(trimmedSource)) ->
            "Invalid characters in source name"
        else -> null
    }

    val effectiveDiskName = if (!alsoRenameDisk) {
        currentDiskName
    } else if (!item.isFolderApp && trimmedSource.isNotBlank() &&
        !trimmedSource.endsWith(".html", ignoreCase = true) &&
        !trimmedSource.endsWith(".htm", ignoreCase = true)
    ) {
        val ext = if (currentDiskName.endsWith(".htm", ignoreCase = true) && !currentDiskName.endsWith(".html", ignoreCase = true)) ".htm" else ".html"
        "$trimmedSource$ext"
    } else {
        trimmedSource
    }

    val hasChanges = trimmedTitle != item.title || (alsoRenameDisk && effectiveDiskName != currentDiskName)
    val focusManager = LocalFocusManager.current
    val isTv = rememberIsAndroidTv()
    val titleTvEdit = rememberTvTextEditState()
    val sourceTvEdit = rememberTvTextEditState()

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(25.dp),
        titleContentColor = CraftTextPrimary,
        textContentColor = CraftTextSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(StealthBlueTint)
                        .border(1.dp, StealthBlue.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.DriveFileRenameOutline,
                        contentDescription = null,
                        tint = StealthBlue,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.rename_dialog_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "Writes directly to source files on disk",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSage
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.rename_dialog_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )

                // App Name -> writes to <title> in HTML (+ manifest.json)
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { updated ->
                        titleInput = updated
                        if (!userEditedSourceName && alsoRenameDisk) {
                            sourceNameInput = MiniAppStorageManager.suggestSourceName(
                                title = updated,
                                isFolderApp = item.isFolderApp,
                                originalSourceName = currentDiskName
                            )
                        }
                    },
                    readOnly = titleTvEdit.readOnly,
                    label = { Text("App Name (HTML <title>)", color = CraftTextSecondary) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isTv) titleTvEdit.stopEditing()
                            else focusManager.clearFocus()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvKeyboardGate(titleTvEdit)
                        .tvDpadEscape(isTv, focusManager)
                        .testTag("rename_title_input"),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        focusedBorderColor = MutedSage,
                        unfocusedBorderColor = CraftBorder,
                        focusedTextColor = CraftTextPrimary,
                        unfocusedTextColor = CraftTextPrimary,
                        cursorColor = MutedSage
                    )
                )

                // Toggle: Also rename source folder / .html file on disk
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .craftDeepWell(cornerRadius = 14.dp, borderColor = CraftBorderSubtle)
                        .clickable {
                            alsoRenameDisk = !alsoRenameDisk
                            if (alsoRenameDisk && !userEditedSourceName) {
                                sourceNameInput = MiniAppStorageManager.suggestSourceName(
                                    title = titleInput,
                                    isFolderApp = item.isFolderApp,
                                    originalSourceName = currentDiskName
                                )
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (item.isFolderApp) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = StealthBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = if (item.isFolderApp) "Rename Source Folder" else "Rename Source .html File",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = CraftTextPrimary
                            )
                            Text(
                                text = "Migrates saved data automatically",
                                style = MaterialTheme.typography.labelSmall,
                                color = CraftTextMuted,
                                fontSize = 10.sp
                            )
                        }
                    }
                    Switch(
                        checked = alsoRenameDisk,
                        onCheckedChange = {
                            alsoRenameDisk = it
                            if (it && !userEditedSourceName) {
                                sourceNameInput = MiniAppStorageManager.suggestSourceName(
                                    title = titleInput,
                                    isFolderApp = item.isFolderApp,
                                    originalSourceName = currentDiskName
                                )
                            }
                        },
                        modifier = Modifier.testTag("rename_disk_toggle"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MutedSageInk,
                            checkedTrackColor = MutedSage,
                            uncheckedThumbColor = CraftTextSecondary,
                            uncheckedTrackColor = CraftSurfaceElevated
                        )
                    )
                }

                if (alsoRenameDisk) {
                    OutlinedTextField(
                        value = sourceNameInput,
                        onValueChange = {
                            userEditedSourceName = true
                            sourceNameInput = it
                        },
                        readOnly = sourceTvEdit.readOnly,
                        label = {
                            Text(
                                text = if (item.isFolderApp) "Folder Name on Storage" else "Filename on Storage",
                                color = CraftTextSecondary
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (isTv) sourceTvEdit.stopEditing()
                                else focusManager.clearFocus()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvKeyboardGate(sourceTvEdit)
                            .tvDpadEscape(isTv, focusManager)
                            .testTag("rename_source_name_input"),
                        shape = RoundedCornerShape(14.dp),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                            unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                            focusedBorderColor = StealthBlue,
                            unfocusedBorderColor = CraftBorder,
                            focusedTextColor = CraftTextPrimary,
                            unfocusedTextColor = CraftTextPrimary,
                            cursorColor = StealthBlue
                        )
                    )
                }

                // Live source diff preview in a Deep Well
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .craftDeepWell(cornerRadius = 12.dp, borderColor = CraftBorderSubtle)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "SOURCE PREVIEW",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.5.sp
                        ),
                        color = CraftTextMuted
                    )
                    Text(
                        text = "<title>${trimmedTitle.ifBlank { item.title }}</title>",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MutedSage,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (alsoRenameDisk && effectiveDiskName.isNotBlank()) {
                        Text(
                            text = "$currentDiskName  ->  $effectiveDiskName",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = StealthBlue,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MatteCrimson
                    )
                }
            }
        },
        confirmButton = {
            CraftSatinButton(
                onClick = {
                    onConfirmRename(
                        trimmedTitle,
                        if (alsoRenameDisk) effectiveDiskName else null
                    )
                },
                enabled = !isBusy && validationError == null && hasChanges,
                modifier = Modifier
                    .height(44.dp)
                    .testTag("confirm_rename_miniapp_button")
            ) {
                Text(
                    text = if (isBusy) "Saving…" else "Rename Source",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (!isBusy && validationError == null && hasChanges) MutedSage else CraftTextMuted,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy
            ) {
                Text("Cancel", color = CraftTextSecondary)
            }
        }
    )
}
