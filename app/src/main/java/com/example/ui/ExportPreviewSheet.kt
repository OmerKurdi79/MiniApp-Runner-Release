package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formatFileSize
import com.example.storage.ExportGroupRow
import com.example.storage.MiniAppBackupManager
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.BurntAmberSatinBottom
import com.example.ui.theme.BurntAmberSatinTop
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftSurfaceSolid
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageInk
import com.example.util.tvFocusHighlight

/**
 * Compact Export Preview sheet shown before creating & sharing a `.miniapp` archive.
 * Safe static web-app files are pre-checked by default; potentially private/runtime
 * files and folders stay unchecked unless the user explicitly opts in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportMiniAppPreviewSheet(
    preview: MiniAppBackupManager.ExportPreview,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirmShare: (Set<String>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedPaths by remember(preview) { mutableStateOf(preview.defaultSelectedPaths) }
    val expandedFolders = remember(preview) { mutableStateMapOf<String, Boolean>() }

    val selectedCount = remember(preview, selectedPaths) {
        preview.files.count { it.relativePath in selectedPaths }
    }
    val selectedBytes = remember(preview, selectedPaths) {
        preview.files.filter { it.relativePath in selectedPaths }.sumOf { it.sizeBytes }
    }
    val sensitiveSelectedCount = remember(preview, selectedPaths) {
        preview.files.count { it.isSensitive && it.relativePath in selectedPaths }
    }
    val skippedSensitiveCount = remember(preview, selectedPaths) {
        preview.files.count { it.isSensitive && it.relativePath !in selectedPaths }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CraftSurfaceSolid,
        shape = RoundedCornerShape(topStart = 25.dp, topEnd = 25.dp),
        scrimColor = Color.Black.copy(alpha = 0.78f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Export Preview",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "${preview.item.title} • ${if (preview.isSingleFile) "single HTML" else "${preview.files.size} files scanned"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("export_preview_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Close Export Preview",
                        tint = CraftTextSecondary
                    )
                }
            }

            // Summary strip + quick select actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 14.dp, borderColor = CraftBorder)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$selectedCount / ${preview.files.size} files selected",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (selectedCount > 0) MutedSage else CraftTextMuted
                    )
                    Text(
                        text = formatFileSize(selectedBytes),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CraftTextSecondary
                    )
                }
                TextButton(
                    onClick = { selectedPaths = preview.defaultSelectedPaths },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("export_preview_safe_defaults_button")
                ) {
                    Text("Safe defaults", fontSize = 11.5.sp, color = MutedSage, fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = { selectedPaths = emptySet() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("export_preview_clear_button")
                ) {
                    Text("None", fontSize = 11.5.sp, color = CraftTextSecondary)
                }
            }

            // Privacy hint banner
            if (sensitiveSelectedCount > 0 || skippedSensitiveCount > 0) {
                val isWarning = sensitiveSelectedCount > 0
                val tint = if (isWarning) BurntAmber else CraftTextSecondary
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isWarning) BurntAmberSatinBottom.copy(alpha = 0.65f)
                            else CraftBorderSubtle.copy(alpha = 0.35f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (isWarning) BurntAmber.copy(alpha = 0.55f) else CraftBorderSubtle,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isWarning) {
                            "$sensitiveSelectedCount flagged file${if (sensitiveSelectedCount == 1) "" else "s"} included. Double-check before sharing."
                        } else {
                            "$skippedSensitiveCount private/runtime file${if (skippedSensitiveCount == 1) "" else "s"} unchecked by default."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isWarning) BurntAmber else CraftTextSecondary
                    )
                }
            }

            // Scrollable file & top-level folder list
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(preview.groups, key = { it.key }) { group ->
                    val expanded = expandedFolders[group.key] == true
                    ExportGroupItemCard(
                        group = group,
                        selectedPaths = selectedPaths,
                        expanded = expanded,
                        onToggleGroup = {
                            val groupPaths = group.files.map { it.relativePath }.toSet()
                            val allSelected = groupPaths.all { it in selectedPaths }
                            selectedPaths = if (allSelected) {
                                selectedPaths - groupPaths
                            } else {
                                selectedPaths + groupPaths
                            }
                        },
                        onToggleExpand = {
                            expandedFolders[group.key] = !expanded
                        },
                        onToggleSingleFile = { path ->
                            selectedPaths = if (path in selectedPaths) {
                                selectedPaths - path
                            } else {
                                selectedPaths + path
                            }
                        }
                    )
                }
            }

            // Confirm share CTA
            CraftSatinButton(
                onClick = { onConfirmShare(selectedPaths) },
                enabled = !isBusy && selectedCount > 0,
                topColor = if (sensitiveSelectedCount > 0) BurntAmberSatinTop else Color(0xFF1F2A24),
                bottomColor = if (sensitiveSelectedCount > 0) BurntAmberSatinBottom else Color(0xFF161E1A),
                borderColor = if (sensitiveSelectedCount > 0) BurntAmber.copy(alpha = 0.6f) else MutedSage.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("export_preview_share_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = if (sensitiveSelectedCount > 0) BurntAmber else MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (selectedCount > 0) {
                            "Share .miniapp (${formatFileSize(selectedBytes)})"
                        } else {
                            "Select at least 1 file"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                }
            }

            Text(
                text = "Saved localStorage, cookies, and tokens are never included.",
                style = MaterialTheme.typography.labelSmall,
                color = CraftTextMuted,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}

@Composable
private fun ExportGroupItemCard(
    group: ExportGroupRow,
    selectedPaths: Set<String>,
    expanded: Boolean,
    onToggleGroup: () -> Unit,
    onToggleExpand: () -> Unit,
    onToggleSingleFile: (String) -> Unit
) {
    val selectedInGroup = group.files.count { it.relativePath in selectedPaths }
    val checkState = when {
        selectedInGroup == 0 -> ToggleableState.Off
        selectedInGroup == group.files.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    val hasWarning = group.files.any { it.isSensitive }
    val accentTint = when {
        selectedInGroup > 0 && hasWarning -> BurntAmber
        selectedInGroup > 0 -> MutedSage
        hasWarning -> BurntAmber.copy(alpha = 0.78f)
        else -> CraftTextMuted
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .craftDeepWell(
                cornerRadius = 14.dp,
                borderColor = when {
                    selectedInGroup > 0 && hasWarning -> BurntAmber.copy(alpha = 0.45f)
                    selectedInGroup > 0 -> MutedSage.copy(alpha = 0.3f)
                    else -> CraftBorderSubtle
                }
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .tvFocusHighlight(cornerRadius = 10.dp)
                .clickable(onClick = onToggleGroup)
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TriStateCheckbox(
                state = checkState,
                onClick = onToggleGroup,
                colors = CheckboxDefaults.colors(
                    checkedColor = if (hasWarning) BurntAmber else MutedSage,
                    checkmarkColor = MutedSageInk,
                    uncheckedColor = CraftTextSecondary
                )
            )
            Icon(
                imageVector = if (group.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                contentDescription = null,
                tint = accentTint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.5.sp
                    ),
                    color = if (selectedInGroup > 0) CraftTextPrimary else CraftTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = if (group.isDirectory) {
                    "$selectedInGroup/${group.files.size} files • ${formatFileSize(group.totalBytes)}"
                } else {
                    formatFileSize(group.totalBytes)
                }
                val warningText = when {
                    selectedInGroup < group.files.size -> group.warningReason
                    hasWarning -> "Contains flagged file${if (group.files.count { it.isSensitive } == 1) "" else "s"}"
                    else -> null
                }
                Text(
                    text = if (warningText != null) "$meta • $warningText" else meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasWarning) BurntAmber.copy(alpha = 0.9f) else CraftTextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (group.isDirectory && group.files.size > 1) {
                IconButton(onClick = onToggleExpand) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse ${group.displayName}" else "Expand ${group.displayName}",
                        tint = CraftTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        AnimatedVisibility(visible = expanded && group.isDirectory && group.files.size > 1) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                group.files.forEach { file ->
                    val checked = file.relativePath in selectedPaths
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggleSingleFile(file.relativePath) }
                            .padding(end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { onToggleSingleFile(file.relativePath) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = if (file.isSensitive) BurntAmber else MutedSage,
                                checkmarkColor = MutedSageInk,
                                uncheckedColor = CraftTextSecondary
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.relativePath.removePrefix("${group.key}/"),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = if (checked) CraftTextPrimary else CraftTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (file.warningReason != null) {
                                Text(
                                    text = "${formatFileSize(file.sizeBytes)} • ${file.warningReason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (file.isSensitive) BurntAmber.copy(alpha = 0.85f) else CraftTextMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(
                                    text = formatFileSize(file.sizeBytes),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CraftTextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
